package tinydroid;

import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.*;
import android.content.res.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.util.DisplayMetrics;
import java.io.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static tinydroid.Sys.tr;

/**
 * What is installed. An APK is opened once, when it is first seen; from then on
 * a few hundred bytes of text and one small picture answer for it, however big
 * the app is.
 */
public final class Apps {
    public static final class App {
        public String file, pkg, label, main, version;
        public int code, target, icon, theme;
        public long size, time;
        public boolean home, system;
        /** Is its name in the language of the device? It may have been looked into when that was another one. */
        public boolean named;
        /** Memory in KiB the app used when it was last left, 0 if unknown. */
        public int ram() { try { return Integer.parseInt(read(new File(DIR, key(file) + ".ram")).trim()); } catch (Exception e) { return 0; } }
        public Bitmap icon() { return BitmapFactory.decodeFile(known(file, ".png").getPath()); }
        public boolean saved() { return state(pkg).exists(); }
    }
    static final File DIR = new File("/data/system/apps");
    /** Counts what comes and goes, for a home screen that is there meanwhile */
    public static int turn;
    /** Apps that come with the system were looked into when the image was made. */
    static final File BUILTIN = new File("/system/etc/apps");
    static File known(String file, String ext) { File f = new File(DIR, key(file) + ext); return f.exists() || !file.startsWith("/system/") ? f : new File(BUILTIN, key(file) + ext); }
    static final int ICON = 56;
    static String key(String file) { return file.substring(1).replace('/', '-'); }
    static File state(String pkg) { return new File("/data/system/state", pkg); }

    static String read(File f) throws IOException {
        try (FileInputStream i = new FileInputStream(f)) { byte[] b = new byte[(int) f.length()]; int n = 0, k; while (n < b.length && (k = i.read(b, n, b.length - n)) > 0) n += k; return new String(b, 0, n, "UTF-8"); }
    }
    /** False: it could not be written. Whoever must not go on without it asks; the rest may ignore that. */
    static boolean write(File f, byte[] b) {
        f.getParentFile().mkdirs();
        // somebody may read it meanwhile, or this process may end: it is there completely, or as it was. (Windows does not replace a file that somebody has open)
        File n = new File(f.getPath() + "." + android.os.Process.myTid() + "~");
        try { try (FileOutputStream o = new FileOutputStream(n)) { o.write(b); } if (!n.renameTo(f)) try (FileOutputStream o = new FileOutputStream(f)) { o.write(b); } return true; } catch (IOException e) { android.util.Log.w("tinydroid", "write " + f, e); return false; } finally { n.delete(); }
    }
    /** APK files and folders of those that belong together, whether anything is known about them or not. */
    static List<File> files() {
        ArrayList<File> l = new ArrayList<>();
        for (String d : new String[] { "/system/app", "/data/app" }) { File[] f = new File(d).listFiles(); if (f != null) for (File x : f) if (x.getName().endsWith(".apk") || !x.getName().startsWith(".") && new File(x, "base.apk").exists()) l.add(x); }
        return l;
    }
    /** Is this file there for this run only? */
    static boolean lent(File f) { return Arrays.asList(android.os.SystemProperties.get("tinydroid.lent").split("/")).contains(f.getName()); }
    /** The languages of the device, in which an app was asked for its name */
    public static String tongues() { return android.os.SystemProperties.get("tinydroid.locales"); }
    static App load(File f) {
        try {
            String[] s = read(known(f.getPath(), ".txt")).split("\n", -1);
            App a = new App();
            long size = Bundles.size(f.getPath());
            if (!s[0].equals("2 " + size)) return null;
            a.file = f.getPath(); a.pkg = s[1]; a.label = s[2]; a.main = s[3]; a.version = s[4];
            String[] n = s[5].split(" ");
            a.code = Integer.parseInt(n[0]); a.target = Integer.parseInt(n[1]); a.icon = Integer.parseInt(n[2]); a.theme = Integer.parseInt(n[3]); a.home = n[4].equals("1");
            a.size = size; a.time = f.lastModified(); a.system = a.file.startsWith("/system/"); a.named = a.system || n.length > 5 && n[5].equals(tongues());
            return a;
        } catch (Exception e) { return null; }
    }
    /** Apps that are known already. */
    public static List<App> list() { ArrayList<App> l = new ArrayList<>(); for (File f : files()) { App a = load(f); if (a != null) l.add(a); } return l; }
    /** Files nobody has looked into yet. */
    public static List<String> fresh() {
        ArrayList<String> l = new ArrayList<>();
        for (File f : files()) if (load(f) == null) l.add(f.getPath());
        String[] n = Bundles.IN.list();
        if (n != null) for (String s : n) { String f = Bundles.IN + "/" + s; if (!s.startsWith(".") && Bundles.named(s) && !Bundles.tried.contains(f)) l.add(f.equals(Bundles.wanted) ? 0 : l.size(), f); }
        return l;
    }
    private static final Object scanning = new Object();
    private static final ThreadLocal<Boolean> looking = new ThreadLocal<>();
    /** Fresh files a lookup could not resolve, by stamp: they may be any package, so no install may assume they are absent. */
    private static final java.util.Map<String, String> unknown = java.util.Collections.synchronizedMap(new java.util.HashMap<>());
    /** Package names of fresh files already parsed, by the same stamp: a miss must not parse them again either. */
    private static final java.util.Map<String, String> names = java.util.Collections.synchronizedMap(new java.util.HashMap<>());
    /** When a file that failed transiently may be tried again, by stamp: retryable, but not on every miss. */
    private static final java.util.Map<String, Long> retry = java.util.Collections.synchronizedMap(new java.util.HashMap<>());
    /**
     * What a fresh file is, for the caches above. Length and modification time
     * alone would survive a file replaced in place with another app of the same
     * size and a preserved time, and the old name (or an old parse failure)
     * would then answer for the new app, so the stamp must change whenever the
     * bytes do, without reading them on the lookup path. Null when no stamp can
     * be had: the file is then parsed uncached, never skipped.
     */
    private static String stamp(String f, File base) {
        // The file's identity is the stamp where change time can be asked: same
        // inode, size, bundle size and change time means same bytes, because no
        // writer can preserve change time -- replacing or repairing contents in
        // place moves it even when size and modification time are put back.
        // That is a stat, not a read: a lookup miss must not stream fresh APKs,
        // however large, just to ask whether they are already known.
        try {
            java.nio.file.Path p = base.toPath();
            java.nio.file.attribute.BasicFileAttributes a = java.nio.file.Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class);
            return f + " " + a.fileKey() + " " + a.size() + " " + Bundles.size(f) + " " + java.nio.file.Files.getAttribute(p, "unix:ctime");
        } catch (Exception e) { return fingerprint(f, base); }
    }
    /** Where change time cannot be asked: central directory plus the manifest bytes, bounded. */
    private static String fingerprint(String f, File base) {
        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(base)) {
            java.util.zip.ZipEntry manifest = z.getEntry("AndroidManifest.xml");
            if (manifest == null) return null;
            java.security.MessageDigest d = java.security.MessageDigest.getInstance("SHA-256");
            int entries = 0, names = 0;
            for (java.util.Enumeration<? extends java.util.zip.ZipEntry> i = z.entries(); i.hasMoreElements();) {
                java.util.zip.ZipEntry e = i.nextElement();
                byte[] name = e.getName().getBytes("UTF-8");
                if (++entries > 65536 || (names += name.length) > 4194304) return null;
                d.update(name);
                for (long v : new long[] { e.getCrc(), e.getSize(), e.getCompressedSize() })
                    for (int shift = 56; shift >= 0; shift -= 8) d.update((byte) (v >>> shift));
            }
            // The claimed size may be unknown or a lie: count what really
            // comes out, and give up on a stamp past the bound.
            try (InputStream in = z.getInputStream(manifest)) {
                byte[] b = new byte[65536]; int n; long all = 0;
                while ((n = in.read(b)) > 0) { if ((all += n) > 16777216) return null; d.update(b, 0, n); }
            }
            StringBuilder s = new StringBuilder(f).append(' ').append(Bundles.size(f)).append(' ');
            for (byte x : d.digest()) s.append(String.format("%02x", x));
            return s.toString();
        } catch (Exception e) { return null; }
    }
    /** Drop cache entries whose stamp no fresh file has any more, once they pile up: a replaced APK's old stamp would otherwise stay for the life of the process. `unknown` entries for files that are still fresh stay: an install must not assume them absent. */
    private static void prune(java.util.Set<String> live, java.util.Set<String> fresh) {
        if (names.size() + unknown.size() + retry.size() <= 256) return;
        synchronized (names) { names.keySet().retainAll(live); }
        synchronized (retry) { retry.keySet().retainAll(live); }
        synchronized (unknown) { unknown.entrySet().removeIf(e -> !live.contains(e.getKey()) && !fresh.contains(e.getValue())); }
    }
    /** The package a fresh file states right now, or null when it cannot be parsed: the answer placeOne needs when no stamp ties a cached name to the bytes that are there. */
    private static String parsedName(String file) { try { return new PackageParser().parsePackage(new File(Bundles.base(file)), 0).packageName; } catch (Throwable e) { return null; } }
    static App find(String pkg) {
        if (pkg == null) return null;
        for (App a : list()) if (a.pkg.equals(pkg)) return a;
        // An APK lent for this run (--app) is installed from the moment the
        // device starts, but nobody has looked into it yet: the first app
        // that asks for it by name must find it, not only adb or the home
        // screen after they have scanned. (Play services asked for this
        // way on a fresh device answered "not implemented".)
        if (Boolean.TRUE.equals(looking.get())) return null;
        // Another thread may be looking already: wait for it, then ask again,
        // rather than answering that the app is not there.
        synchronized (scanning) {
            for (App a : list()) if (a.pkg.equals(pkg)) return a;
            looking.set(true);
            try {
                java.util.Set<String> live = new java.util.HashSet<>(), seen = new java.util.HashSet<>();
                for (String f : fresh()) { seen.add(f);
                    if (Bundles.named(f)) continue; // an archive is installed by opening it, not by a lookup
                    File base = new File(Bundles.base(f));
                    String stamp = stamp(f, base);
                    if (stamp != null) live.add(stamp);
                    Long again = stamp == null ? null : retry.get(stamp);
                    if (again != null && again > System.currentTimeMillis()) { unknown.put(stamp, f); continue; }
                    String name = stamp == null ? null : names.get(stamp);
                    if (name == null) try { name = new PackageParser().parsePackage(base, 0).packageName; if (stamp != null) { names.put(stamp, name); retry.remove(stamp); unknown.remove(stamp); } else names.put("\0" + f, name);
                    // Without a stamp this parse cannot be shown to be the file an
                    // unresolved entry is about, so that entry stands: clearing it
                    // by path could clear a real-stamp entry for different bytes.
                    // Its name is kept under the null-path key, and placeOne
                    // asks the file again before trusting it there.
                    }
                    // A failure may be the file (damaged) or the moment (out of
                    // memory, a transient read error wrapped as a parse failure):
                    // the exception does not reliably say which, so nothing is
                    // cached forever against the unchanged APK. It rests for a
                    // minute instead, so a file that keeps failing is not reparsed
                    // on every unrelated miss, and is tried again after that.
                    catch (Throwable e) { if (stamp != null) retry.put(stamp, System.currentTimeMillis() + 60000); else names.remove("\0" + f); unknown.put(stamp != null ? stamp : "\0" + f, f); continue; }
                    if (!pkg.equals(name)) continue; // somebody else: leave its icon and filters to the home screen
                    // add() can fail transiently (icon, assets, writing what is known)
                    // after a successful parse: that is not a parse failure, so it is
                    // not negative-cached and a later lookup retries it.
                    App a = add(f);
                    if (a != null && a.pkg.equals(pkg)) return a;
                    unknown.put(stamp != null ? stamp : "\0" + f, f);
                }
                prune(live, seen);
            } finally { looking.remove(); }
        }
        return null;
    }

    // ---- what apps take from each other ----
    static final class Door { App app; String name, label; }
    /** The filters for things that are sent or opened lie next to what else is known about an app, read when somebody shares. */
    private static void doors(String file, PackageParser.Package p) {
        android.os.Parcel q = android.os.Parcel.obtain();
        ArrayList<Object[]> l = new ArrayList<>();
        for (PackageParser.Activity x : p.activities) for (IntentFilter i : x.intents) if (x.info.enabled && i.hasCategory(Intent.CATEGORY_DEFAULT) && (i.hasAction(Intent.ACTION_SEND) || i.hasAction(Intent.ACTION_SEND_MULTIPLE) || i.hasAction(Intent.ACTION_EDIT) || i.hasAction(Intent.ACTION_VIEW) && (i.countDataSchemes() == 0 || i.hasDataScheme("content") || i.hasDataScheme("file")))) l.add(new Object[] { x, i });
        q.writeInt(l.size());
        for (Object[] o : l) { PackageParser.Activity x = (PackageParser.Activity) o[0]; q.writeString(x.info.name); q.writeString(x.info.nonLocalizedLabel == null ? "" : x.info.nonLocalizedLabel.toString()); ((IntentFilter) o[1]).writeToParcel(q, 0); }
        write(new File(DIR, key(file) + ".act"), q.marshall());
        q.recycle();
    }
    /** Components of other apps that take this; `name` is what the data is called. */
    static List<Door> doors(Intent i, String type, String name) {
        ArrayList<Door> l = new ArrayList<>();
        String act = String.valueOf(i.getAction());
        android.net.Uri u = act.startsWith(Intent.ACTION_SEND) ? null : android.net.Uri.parse("content://" + Store.DOCS + "/document/primary%3A" + android.net.Uri.encode(name));
        for (App a : list()) {
            if (a.home || a.pkg.equals(Pm.get().app.packageName)) continue;
            File f = new File(DIR, key(a.file) + ".act");
            android.os.Parcel p = android.os.Parcel.obtain();
            try {
                if (!f.exists()) doors(a.file, new PackageParser().parsePackage(new File(a.file), 0));
                byte[] b = java.nio.file.Files.readAllBytes(f.toPath());
                p.unmarshall(b, 0, b.length); p.setDataPosition(0);
                for (int n = p.readInt(); n > 0; n--) {
                    Door d = new Door(); d.app = a; d.name = p.readString(); d.label = p.readString();
                    if (d.label.isEmpty()) d.label = a.label;
                    IntentFilter x = IntentFilter.CREATOR.createFromParcel(p);
                    boolean twice = false;
                    for (Door o : l) twice |= o.app == a && o.name.equals(d.name);
                    if (!twice && x.match(act, type, u == null ? null : "content", u, null, "tinydroid") >= 0) l.add(d);
                }
            } catch (Exception e) { android.util.Log.w("tinydroid", "filters of " + a.pkg + ": " + e); } finally { p.recycle(); }
        }
        return l;
    }
    /** Have other people signed this APK than the app that is there? No verified signer on either side counts as other: an update may only keep the old app's data when sameness is proven, never when it merely cannot be disproven. */
    static boolean other(String file, App a) { return other(Sys.certs(Bundles.base(file)), a); }
    private static boolean other(byte[][] s, App a) { byte[][] t = Sys.certs(Bundles.base(a.file)); return a.system || s == null || s.length <= 1 || t == null || t.length <= 1 || !Adb.same(s, t); }
    /** One install at a time: the refusal checks and the swap below are one decision, and two installs of one package must not interleave them. */
    private static final Object placing = new Object();
    /** An APK or a folder of them (`Bundles.order`) that was checked gets its place among the apps, that of an older version if there is one. `from`: the app that brought it */
    static App place(File apk, String pkg, String from) { synchronized (placing) { return placeOne(apk, pkg, from); } }
    private static boolean moveAside(File a, File b) { return !a.exists() || Store.move(a, b); }
    /** Staged parts go back where they came from: staging moved the source, so deleting the stage on failure would destroy the only copy. What cannot go back stays staged for a retry, and is logged, never silently deleted. */
    private static void unstage(File apk, File stage, boolean parts) {
        boolean ok = true;
        if (parts) { File[] f = stage.listFiles(); if (f != null) for (File x : f) { File back = new File(apk, x.getName()); if (!back.exists() && !Store.move(x, back)) ok = false; } }
        else if (stage.exists() && !apk.exists() && !Store.move(stage, apk)) ok = false;
        if (ok) rm(stage); else android.util.Log.e("tinydroid", "staged app could not go back to " + apk + "; kept at " + stage);
    }
    /** A backup goes back, checked and retried once. Failure keeps the backup where it is and says so: the old app must not silently be missing. */
    private static boolean restore(File bak, File dest, String what) {
        if (!bak.exists()) return true;
        if (Store.move(bak, dest) || Store.move(bak, dest)) return true;
        android.util.Log.e("tinydroid", "cannot restore " + what + " from " + bak + " to " + dest + "; backup kept");
        return false;
    }
    private static App placeOne(File apk, String pkg, String from) {
        App old = find(pkg);
        boolean parts = apk.isDirectory();
        File to = new File(Bundles.IN, parts ? pkg : pkg + ".apk");
        // find() answering null is not proof of absence while a fresh installed
        // APK could not be resolved: it may be this package, and placing over it
        // would skip the signature check and keep its data. Refuse until it can
        // be resolved, rather than treating indeterminate as not installed.
        if (old == null && to.exists()) {
            String at = stamp(to.getPath(), new File(Bundles.base(to.getPath())));
            String there = at == null ? null : names.get(at);
            if (there == null) there = parsedName(to.getPath());
            if (there == null || there.equals(pkg)) return null;
        }
        if (old == null) {
            java.util.List<java.util.Map.Entry<String, String>> unresolved;
            synchronized (unknown) { unresolved = new ArrayList<>(unknown.entrySet()); }
            for (java.util.Map.Entry<String, String> u : unresolved) {
                // An entry is only about the file as it was when it failed: if the
                // file has been replaced since, its stamp differs and the entry
                // says nothing about what is there now. Without a stamp that
                // cannot be shown either way, so the entry stands.
                String now = stamp(u.getValue(), new File(Bundles.base(u.getValue())));
                // Only a stamp that differs proves the file was replaced.
                // Without one the entry stands, real-stamp entries included.
                if (now != null && !u.getKey().equals(now)) { unknown.remove(u.getKey()); continue; }
                String name = names.get(u.getKey());
                // A name cached under the null-path key may be for bytes
                // since replaced, and a real-stamp entry may have no name
                // at all: ask the file itself before letting it clear, or
                // block, this install. A matching stamp needs no asking.
                if (now == null || name == null) name = parsedName(u.getValue());
                if ((name == null || name.equals(pkg)) && fresh().contains(u.getValue())) return null;
            }
        }
        // Whoever brought it, an APK whose signer cannot be verified does not
        // come in, and never over an app signed by somebody else.
        byte[][] certs = Sys.certs(Bundles.base(apk.getPath()));
        if (certs == null || certs.length <= 1) return null;
        if (old != null && other(certs, old)) return null;
        to.getParentFile().mkdirs();
        // Stage the new app beside its place and prove it parses before the
        // old one is touched: a failed update must leave the working app,
        // its saved state and its record exactly as they were.
        String tag = ".place-" + android.os.Process.myTid() + "-" + System.nanoTime();
        File stage = new File(Bundles.IN, tag);
        boolean staged;
        if (parts) { stage.mkdirs(); staged = true; for (String x : Bundles.parts(apk.getPath())) { File f = new File(x); if (!Store.move(f, new File(stage, f.getName()))) { staged = false; break; } } }
        else staged = Store.move(apk, stage);
        if (!staged) { unstage(apk, stage, parts); return null; }
        try {
            PackageParser.Package p = new PackageParser().parsePackage(stage, 0);
            if (!pkg.equals(p.packageName)) throw new IOException(pkg + " is " + p.packageName);
            face(new App(), p, stage.getPath());
        } catch (Throwable e) { android.util.Log.w("tinydroid", "cannot install " + apk, e); unstage(apk, stage, parts); return null; }
        // The old app waits aside, whole, until the new one is known good.
        File bakState = new File(state(pkg).getPath() + tag), bakLib = new File("/data/app-lib/" + pkg + tag), bakFile = new File(Bundles.IN, tag + "-old");
        java.util.Map<String, byte[]> record = new java.util.HashMap<>();
        // A record that is there but cannot be read is not an absent one:
        // rollback must leave it in place, never delete it as if the old
        // app had none.
        java.util.Set<String> unreadable = new java.util.HashSet<>();
        if (old != null) for (String ext : new String[] { ".txt", ".png", ".ram", ".end", ".act", ".from" }) {
            File f = new File(DIR, key(old.file) + ext);
            try { if (f.exists()) record.put(ext, java.nio.file.Files.readAllBytes(f.toPath())); } catch (IOException e) { unreadable.add(ext); android.util.Log.e("tinydroid", "cannot read record " + f + " before install; rollback will leave it in place", e); }
        }
        boolean toThere = to.exists();
        boolean stateAside = old == null || moveAside(state(pkg), bakState);
        boolean libAside = old == null || moveAside(new File("/data/app-lib/" + pkg), bakLib);
        boolean fileAside = old == null || Store.move(new File(old.file), bakFile);
        boolean backed = stateAside && libAside && fileAside;
        boolean moved = false;
        java.util.List<File> inPlace = new ArrayList<>();
        if (backed) {
            // one by one: Windows does not rename a folder as long as somebody reads one of the files in it
            if (parts) { to.mkdirs(); moved = true; for (String x : Bundles.parts(stage.getPath())) { File f = new File(x); if (!Store.move(f, new File(to, f.getName()))) { moved = false; break; } inPlace.add(new File(to, f.getName())); } }
            else moved = Store.move(stage, to);
            if (moved) to.setLastModified(System.currentTimeMillis());
        }
        App a = moved ? add(to.getPath()) : null;
        if (a == null) {
            // Only what this attempt displaced may be deleted. When the
            // backup move failed, the working old app may still be at
            // `to`, and rm(to) would delete it; when `to` was already
            // there and is not the old app's place, it is not ours either.
            boolean ours = backed && (!toThere || old != null && old.file.equals(to.getPath()));
            // The new app goes back where it came from, moved or not:
            // staging took the only copy, so deleting it at `to` when
            // add() refuses it would destroy it instead of leaving it
            // for a retry. Only once it is back may `to` be cleared
            // for the old app below; what cannot go back stays at
            // `to`, logged, never silently deleted.
            boolean returned = true;
            if (moved && !parts) returned = Store.move(to, stage);
            else for (File x : inPlace) returned &= Store.move(x, new File(stage, x.getName()));
            // What could not go back is stranded at `to`. Move it aside
            // into a hidden quarantine if it will move at all, so `to`
            // can be cleared and the old app restored whole; both copies
            // are preserved either way, and nothing stranded is deleted.
            File stranded = new File(Bundles.IN, tag + "-stranded");
            boolean clear = returned;
            if (!returned) {
                clear = true;
                boolean aside = false;
                if (moved && !parts) { if (to.exists()) { aside = Store.move(to, stranded); clear = aside; } }
                else for (File x : inPlace) if (x.exists()) { stranded.mkdirs(); if (Store.move(x, new File(stranded, x.getName()))) aside = true; else clear = false; }
                if (!clear) android.util.Log.e("tinydroid", "new app could not go back to " + apk + " or aside to " + stranded + "; kept at " + to);
                else if (aside) android.util.Log.e("tinydroid", "new app could not go back to " + apk + "; kept at " + stranded);
            }
            if (ours && clear) rm(to);
            unstage(apk, stage, parts);
            // Stranded at `to`, the new app may be this package as far as
            // any later install can tell: it must not assume absence.
            // Keyed by stamp where one can be had, so the entry stands
            // while those exact bytes are there and only then.
            if (!clear) { String stamp = stamp(to.getPath(), new File(Bundles.base(to.getPath()))); unknown.put(stamp != null ? stamp : "\0" + to.getPath(), to.getPath()); }
            if (old != null) {
                // Restoring the old backup into a `to` that still holds
                // stranded parts of the new app would merge the two into
                // one mixed installation. Keep the backup aside -- app,
                // state and libraries, with the record left unwritten --
                // logged and marked unknown above, until it can be
                // restored into a clean place.
                boolean mixed = !clear && fileAside && old.file.equals(to.getPath());
                if (mixed) {
                    android.util.Log.e("tinydroid", "old app " + pkg + " not restored into mixed " + to + "; backups kept aside at " + bakFile + ", " + bakState + " and " + bakLib);
                } else {
                    boolean back = true;
                    if (fileAside) back &= restore(bakFile, new File(old.file), "app " + pkg);
                    if (stateAside) back &= restore(bakState, state(pkg), "state of " + pkg);
                    if (libAside) back &= restore(bakLib, new File("/data/app-lib/" + pkg), "libraries of " + pkg);
                    for (String ext : new String[] { ".txt", ".png", ".ram", ".end", ".act", ".from" }) {
                        File f = new File(DIR, key(old.file) + ext);
                        if (record.containsKey(ext)) { if (!write(f, record.get(ext))) android.util.Log.e("tinydroid", "cannot restore record " + f); }
                        else if (unreadable.contains(ext)) android.util.Log.e("tinydroid", "record " + f + " was unreadable before install; leaving it in place");
                        else f.delete();
                    }
                    // Not back whole: no later install may assume this package
                    // is absent while its backup waits to be restored.
                    if (!back) unknown.put("\0" + old.file, old.file);
                }
            }
            return null;
        }
        rm(stage);
        if (old != null) { rm(bakState); rm(bakLib); rm(bakFile); if (!old.file.equals(to.getPath())) lost(old.file); }
        if (from != null) write(new File(DIR, key(a.file) + ".from"), from.getBytes());
        turn++;
        Pm.get().changed(pkg);
        Am.get().news(Intent.ACTION_PACKAGE_ADDED, pkg, old != null);
        if (old != null) Am.get().news(Intent.ACTION_PACKAGE_REPLACED, pkg, true);
        return a;
    }
    /** The app that has really brought this one, as long as it is there. Null for everything else: a file that somebody has opened from outside, adb, the system */
    static String from(App a) { File f = new File(DIR, key(a.file) + ".from"); try { String s = f.exists() ? read(f) : null; return s == null || s.equals(Pm.get().app.packageName) || find(s) != null ? s : null; } catch (IOException e) { return null; } }
    /**
     * A new file can be another version of an app that is there: it takes its place and keeps its data, if the same
     * people have signed it. Returns why it may not come in, else null. Files that were only lent for this run
     * (tinydroid some.apk) replace nothing.
     */
    static String arrive(String file) {
        File f = new File(file);
        if (!file.startsWith("/data/app/") || load(f) != null || lent(f)) return null;
        String pkg;
        try { pkg = new PackageParser().parsePackage(f, 0).packageName; } catch (PackageParser.PackageParserException e) { return null; }
        String why = Bundles.fits(file) ? null : tr("This app only has code for other processors, not for arm64-v8a.");
        // Judged here, removed in add() only once the new app is recorded:
        // deleting the old one first would lose it to any later failure.
        for (App a : list()) if (why == null && a.pkg.equals(pkg) && !a.file.equals(file) && other(file, a)) why = tr("Its signature doesn't match the {0} that is already installed.", a.label);
        if (why == null) return null;
        rm(f);
        return tr("Not installed. {0}", why);
    }
    /** Name, icon and main activity of an APK, wherever it lies. */
    static Bitmap face(App a, PackageParser.Package p, String file) throws IOException {
        a.pkg = p.packageName; a.version = p.mVersionName == null ? "" : p.mVersionName; a.code = p.mVersionCode; a.target = p.applicationInfo.targetSdkVersion;
        PackageParser.Activity m = null;
        for (PackageParser.Activity x : p.activities) for (IntentFilter i : x.intents) if (i.hasAction(Intent.ACTION_MAIN)) {
            if (i.hasCategory(Intent.CATEGORY_HOME)) a.home = true;
            if (m == null && i.hasCategory(Intent.CATEGORY_LAUNCHER) && x.info.enabled) m = x;
        }
        if (m == null && a.home) for (PackageParser.Activity x : p.activities) for (IntentFilter i : x.intents) if (m == null && i.hasCategory(Intent.CATEGORY_HOME)) m = x;
        int label = p.applicationInfo.labelRes; CharSequence name = p.applicationInfo.nonLocalizedLabel;
        a.icon = p.applicationInfo.icon; a.theme = p.applicationInfo.theme;
        if (m != null) { a.main = m.info.name; if (m.info.labelRes != 0) label = m.info.labelRes; else if (m.info.nonLocalizedLabel != null) { name = m.info.nonLocalizedLabel; label = 0; } if (m.info.icon != 0) a.icon = m.info.icon; }
        int[] d = Sys.display();
        DisplayMetrics dm = new DisplayMetrics();
        dm.setToDefaults(); dm.densityDpi = d[2]; dm.density = dm.scaledDensity = d[2] / 160f; dm.widthPixels = d[0]; dm.heightPixels = d[1]; dm.xdpi = dm.ydpi = d[2];
        AssetManager.Builder q0 = new AssetManager.Builder().addApkAssets(ApkAssets.loadFromPath("/system/framework/framework-res.apk", ApkAssets.PROPERTY_SYSTEM));
        for (String s : Bundles.parts(file)) q0.addApkAssets(ApkAssets.loadFromPath(s));
        try (AssetManager am = q0.build()) {
            @SuppressWarnings("deprecation") Resources r = new Resources(am, dm, new Configuration(Boot.config()));
            if (label != 0) try { name = r.getText(label); } catch (Resources.NotFoundException e) { }
            a.label = name == null ? a.pkg : name.toString().replace('\n', ' ');
            int px = ICON * d[2] / 160;
            Bitmap b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
            try {
                Drawable i = r.getDrawable(a.icon != 0 ? a.icon : android.R.drawable.sym_def_app_icon, null);
                Canvas c = new Canvas(b);
                if (i instanceof AdaptiveIconDrawable) {
                    // both layers reach 25 % beyond the visible square on every side
                    AdaptiveIconDrawable z = (AdaptiveIconDrawable) i;
                    Paint q = new Paint(1);
                    Bitmap k = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
                    Canvas kc = new Canvas(k);
                    for (Drawable y : new Drawable[] { z.getBackground(), z.getForeground() }) if (y != null) { y.setBounds(-px / 4, -px / 4, px + px / 4, px + px / 4); y.draw(kc); }
                    q.setShader(new BitmapShader(k, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
                    c.drawRoundRect(0, 0, px, px, px * 0.27f, px * 0.27f, q);
                    k.recycle();
                } else { i.setBounds(0, 0, px, px); i.draw(c); }
            } catch (Throwable e) { android.util.Log.w("tinydroid", "icon of " + a.pkg + ": " + e); }
            return b;
        }
    }
    /** Look into an APK and remember what matters. */
    public static App add(String file) {
        try {
            if (Bundles.named(file)) return Bundles.arrived(file);
            String why = arrive(file);
            if (why != null) { Sys.host("toast 6000 " + why); return null; }
            File f = new File(file);
            PackageParser.Package p = new PackageParser().parsePackage(f, 0);
            App a = new App();
            a.file = file; a.main = ""; a.size = Bundles.size(file);
            // (before its name: should that be another language by then, the app is asked once more)
            String in = tongues();
            Bitmap b = face(a, p, file);
            // The duplicate below is removed only for a signer that
            // matches. arrive() judges that, but it is skipped when a
            // record of this file's size is already known, so a
            // same-size replacement must be judged here too, before
            // the duplicate, its state, or its record is touched.
            if (file.startsWith("/data/app/") && !lent(f)) for (App dup : list()) if (dup.pkg.equals(a.pkg) && !dup.file.equals(file) && other(file, dup)) { Sys.host("toast 6000 " + tr("Not installed. {0}", tr("Its signature doesn't match the {0} that is already installed.", dup.label))); rm(f); return null; }
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
            b.recycle();
            write(new File(DIR, key(file) + ".png"), o.toByteArray());
            doors(file, p);
            write(new File(DIR, key(file) + ".txt"), ("2 " + a.size + "\n" + a.pkg + "\n" + a.label + "\n" + a.main + "\n" + a.version + "\n" + a.code + " " + a.target + " " + a.icon + " " + a.theme + " " + (a.home ? 1 : 0) + " " + in).getBytes("UTF-8"));
            // It is in: an older copy of the same app, whose signer arrive()
            // already matched, now goes, with its saved state as before.
            if (file.startsWith("/data/app/") && !lent(f)) for (App dup : list()) if (dup.pkg.equals(a.pkg) && !dup.file.equals(file)) { rm(state(a.pkg)); rm(new File("/data/app-lib/" + a.pkg)); forget(dup); rm(new File(dup.file)); }
            return a;
        } catch (Throwable e) {
            android.util.Log.e("tinydroid", "cannot install " + file, e);
            return null;
        }
    }
    static void rm(File f) {
        // what a link leads to stays: never follow one, however it got there
        try {
            java.nio.file.Files.walkFileTree(f.toPath(), new java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
                public java.nio.file.FileVisitResult visitFile(java.nio.file.Path x, java.nio.file.attribute.BasicFileAttributes at) { x.toFile().delete(); return java.nio.file.FileVisitResult.CONTINUE; }
                public java.nio.file.FileVisitResult postVisitDirectory(java.nio.file.Path x, java.io.IOException e) { x.toFile().delete(); return java.nio.file.FileVisitResult.CONTINUE; }
                public java.nio.file.FileVisitResult visitFileFailed(java.nio.file.Path x, java.io.IOException e) { x.toFile().delete(); return java.nio.file.FileVisitResult.CONTINUE; }
            });
        } catch (java.io.IOException e) { }
    }
    /** Forget everything an app has stored, and what it has been allowed. */
    public static void clear(App a) { clear(a.pkg); }
    static void clear(String pkg) {
        for (File f : new File[] { new File("/data/user/0", pkg), new File("/data/user_de/0", pkg), state(pkg), new File(Pm.GRANTS, pkg), new File("/data/system/refusals", pkg), new File(Store.ROOT, "Android/data/" + pkg), new File(Bundles.OBB, pkg) }) rm(f);
        Accounts.gone(pkg); Sync.gone(pkg); Ops.get().reset(pkg);
        if (Pm.get().app != null && Pm.get().app.packageName.equals(pkg)) Pm.granted.clear();
    }
    /** What is known about a file is not true any more. */
    static void forget(App a) { lost(a.file); }
    /** What is known about an app that is not there any more, or not as it was */
    static void lost(String file) { for (String e : new String[] { ".txt", ".png", ".ram", ".end", ".act", ".from" }) new File(DIR, key(file) + e).delete(); }
    public static void remove(App a) {
        clear(a);
        rm(new File("/data/app-lib/" + a.pkg));
        forget(a);
        Accounts.gone(a.pkg);
        Sync.gone(a.pkg);
        rm(new File(a.file)); rm(new File(Bundles.OBB, a.pkg));
        turn++;
        Sys.host("removed " + a.file);
        Pm.get().changed(a.pkg);
        Am.get().news(Intent.ACTION_PACKAGE_REMOVED, a.pkg, false);
        Am.get().news(Intent.ACTION_PACKAGE_FULLY_REMOVED, a.pkg, false);
    }
    static ActivityInfo info(App a) {
        ActivityInfo i = new ActivityInfo();
        ApplicationInfo p = i.applicationInfo = new ApplicationInfo();
        p.packageName = i.packageName = a.pkg; p.uid = Pm.get().uidFor(a.pkg); p.targetSdkVersion = a.target; p.icon = i.icon = a.icon; p.theme = a.theme; p.processName = i.processName = a.pkg; p.nonLocalizedLabel = i.nonLocalizedLabel = a.label; p.enabled = i.enabled = i.exported = true; p.flags = ApplicationInfo.FLAG_INSTALLED | (a.system ? ApplicationInfo.FLAG_SYSTEM : 0) | ApplicationInfo.FLAG_HAS_CODE; Pm.place(p, Bundles.base(a.file));
        i.name = a.main;
        return i;
    }
}

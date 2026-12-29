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
        // Backups a failed install had to leave aside go back first, once
        // what stranded in their place is gone; while it is still there
        // that place is not an installed app, however it parses.
        java.util.Set<String> blocked = recoverAside(false);
        for (App a : list()) if (a.pkg.equals(pkg) && !blocked.contains(a.file)) return a;
        // An APK lent for this run (--app) is installed from the moment the
        // device starts, but nobody has looked into it yet: the first app
        // that asks for it by name must find it, not only adb or the home
        // screen after they have scanned. (Play services asked for this
        // way on a fresh device answered "not implemented".)
        if (Boolean.TRUE.equals(looking.get())) return null;
        // Another thread may be looking already: wait for it, then ask again,
        // rather than answering that the app is not there.
        synchronized (scanning) {
            for (App a : list()) if (a.pkg.equals(pkg) && !blocked.contains(a.file)) return a;
            looking.set(true);
            try {
                java.util.Set<String> live = new java.util.HashSet<>(), seen = new java.util.HashSet<>();
                for (String f : fresh()) { seen.add(f); if (blocked.contains(f)) continue;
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
        if (parts) {
            java.util.List<File> back = new ArrayList<>();
            File[] f = stage.listFiles();
            if (f != null) for (File x : f) { File there = new File(apk, x.getName()); if (there.exists() || !Store.move(x, there)) ok = false; else back.add(there); }
            // A partial return splits the bundle and a retry from the
            // source would silently be incomplete: reunite it in the
            // stage, whole and recoverable, instead.
            if (!ok) for (File x : back) if (!Store.move(x, new File(stage, x.getName()))) android.util.Log.e("tinydroid", "part " + x + " could not rejoin its bundle at " + stage);
        }
        else if (stage.exists() && !apk.exists() && !Store.move(stage, apk)) ok = false;
        if (ok) rm(stage); else android.util.Log.e("tinydroid", "staged app could not go back to " + apk + "; kept whole at " + stage);
    }
    /** A backup goes back, checked and retried once. Failure keeps the backup where it is and says so: the old app must not silently be missing. */
    private static boolean restore(File bak, File dest, String what) {
        if (!bak.exists()) return true;
        if (Store.move(bak, dest) || Store.move(bak, dest)) return true;
        android.util.Log.e("tinydroid", "cannot restore " + what + " from " + bak + " to " + dest + "; backup kept");
        return false;
    }
    private static final String[] RECORD = { ".txt", ".png", ".ram", ".end", ".act", ".from" };
    /** What is known about a file, read before an install may overwrite it. A record that is there but cannot be read is not an absent one: rollback must leave it in place, never delete it as if there were none. */
    private static java.util.Map<String, byte[]> snapshot(String file, java.util.Set<String> unreadable) {
        java.util.Map<String, byte[]> record = new java.util.HashMap<>();
        for (String ext : RECORD) {
            File f = new File(DIR, key(file) + ext);
            try { if (f.exists()) record.put(ext, java.nio.file.Files.readAllBytes(f.toPath())); } catch (IOException e) { unreadable.add(ext); android.util.Log.e("tinydroid", "cannot read record " + f + " before install; rollback will leave it in place", e); }
        }
        return record;
    }
    /** False when a part that was there could not be written back: the record at `file` is then not the snapshot, and whoever reports the app restored must not claim it whole. */
    private static boolean restoreRecord(String file, java.util.Map<String, byte[]> record, java.util.Set<String> unreadable) {
        boolean ok = true;
        for (String ext : RECORD) {
            File f = new File(DIR, key(file) + ext);
            if (record.containsKey(ext)) { if (!write(f, record.get(ext))) { ok = false; android.util.Log.e("tinydroid", "cannot restore record " + f); } }
            else if (unreadable.contains(ext)) android.util.Log.e("tinydroid", "record " + f + " was unreadable before install; leaving it in place");
            else f.delete();
        }
        return ok;
    }
    /**
     * State or libraries aside go back only into a place that is empty.
     * True only when they are back or were genuinely not aside: a failed
     * move, or a destination that is there meanwhile, keeps the aside
     * copy whole and answers false, so the app stays blocked instead of
     * becoming available without its data. The destination is never
     * overwritten or merged into: either copy could be the one that
     * matters, and losing the aside one silently is the failure this
     * guards against.
     */
    private static boolean restoreData(File bak, File dest, String what) {
        if (!bak.exists()) return true;
        if (dest.exists()) { android.util.Log.e("tinydroid", what + " kept aside at " + bak + "; " + dest + " is there, so it is not restored over it"); return false; }
        return restore(bak, dest, what);
    }
    /** Is any state or libraries backup for this package still aside? */
    private static boolean dataAside(String pkg) {
        for (String dir : new String[] { "/data/system/state", "/data/app-lib" }) { File[] f = new File(dir).listFiles(); if (f != null) for (File x : f) if (x.getName().startsWith(pkg + ".place-")) return true; }
        return false;
    }
    /**
     * An occupant's record, kept beside its backup: recording the new
     * app overwrites the record at the place, and a recovery in a later
     * run has no memory of the snapshot placeOne took, so without this
     * the occupant would come back under the failed app's record.
     * Lengths in RECORD order: -1 absent, -2 there but unreadable.
     */
    private static File occRecordFile(String tag) { return new File(Bundles.IN, tag + "-occupant-record"); }
    private static boolean keepRecordAside(String tag, java.util.Map<String, byte[]> record, java.util.Set<String> unreadable) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            for (String ext : RECORD) {
                if (unreadable.contains(ext)) out.writeInt(-2);
                else if (record.containsKey(ext)) { out.writeInt(record.get(ext).length); out.write(record.get(ext)); }
                else out.writeInt(-1);
            }
            out.flush();
            return write(occRecordFile(tag), bytes.toByteArray());
        } catch (IOException e) { android.util.Log.e("tinydroid", "cannot keep occupant record aside at " + occRecordFile(tag), e); return false; }
    }
    /** The record kept aside, or null when there is none that can be read whole: recovery then rebuilds it from the restored bytes. */
    private static java.util.Map<String, byte[]> keptRecord(String tag, java.util.Set<String> unreadable) {
        File f = occRecordFile(tag);
        if (!f.exists()) return null;
        try (DataInputStream in = new DataInputStream(new FileInputStream(f))) {
            java.util.Map<String, byte[]> record = new java.util.HashMap<>();
            for (String ext : RECORD) {
                int n = in.readInt();
                if (n == -2) unreadable.add(ext);
                else if (n >= 0) { if (n > 67108864) throw new IOException("record part " + ext + " claims " + n + " bytes"); byte[] b = new byte[n]; in.readFully(b); record.put(ext, b); }
                else if (n != -1) throw new IOException("record part " + ext + " claims " + n + " bytes");
            }
            return record;
        } catch (IOException e) { android.util.Log.e("tinydroid", "cannot read occupant record kept aside at " + f + "; rebuilding it from the restored occupant", e); return null; }
    }
    /**
     * A recovered occupant gets its own record back: the one kept aside
     * when there is one, else one rebuilt from its restored bytes.
     * Rebuilding must not delete a duplicate of the same package that
     * is installed elsewhere (add() removes duplicates with their
     * state), and a record that cannot be restored or rebuilt is
     * dropped rather than left describing the failed app, so a later
     * lookup parses the occupant afresh instead of trusting it.
     */
    private static void occupantRecord(String tag, File dest) {
        java.util.Set<String> unreadable = new java.util.HashSet<>();
        java.util.Map<String, byte[]> record = keptRecord(tag, unreadable);
        if (record != null && restoreRecord(dest.getPath(), record, unreadable)) { rm(occRecordFile(tag)); return; }
        if (record != null) android.util.Log.e("tinydroid", "occupant record for " + dest + " could not be restored whole; rebuilding it");
        lost(dest.getPath());
        String pkg = parsedName(dest.getPath());
        boolean duplicate = false;
        if (pkg != null) for (App a : list()) if (a.pkg.equals(pkg) && !a.file.equals(dest.getPath())) duplicate = true;
        if (duplicate) android.util.Log.e("tinydroid", "recovered occupant " + pkg + " at " + dest + " duplicates an installed copy; its record is left unwritten for a lookup to judge");
        else if (add(dest.getPath(), true) == null) { lost(dest.getPath()); android.util.Log.e("tinydroid", "recovered occupant at " + dest + " cannot be recorded; kept there without a record"); }
        rm(occRecordFile(tag));
    }
    private static final Object recovering = new Object();
    private static long asideStamp = Long.MIN_VALUE;
    private static boolean asideCached;
    private static java.util.Set<String> asideBlocked = new java.util.HashSet<>();
    /** A restored backup add() refused to record, by its place: when recording it may be tried again. It stays blocked and unknown meanwhile, its state and libraries stay aside, and a lookup must not toast the same refusal on every miss. */
    private static final java.util.Map<String, Long> asideRefused = new java.util.HashMap<>();
    /**
     * Is the app at `dest` recorded as `pkg`, recording it now if not?
     * False when recording is refused, or was refused so recently that
     * trying again would only toast the same refusal: whoever holds its
     * state or libraries aside must keep them aside and the place
     * blocked, because recording a duplicate elsewhere removes the
     * state and libraries at the place, and a refused app is not
     * installed however whole its bytes are. A forced recovery (an
     * install attempt) tries at once, refusal or not.
     */
    private static boolean recordAside(File dest, String pkg, boolean force, java.util.Set<String> tried) {
        App known = load(dest);
        if (known != null && known.pkg.equals(pkg)) { asideRefused.remove(dest.getPath()); return true; }
        if (!tried.add(dest.getPath())) return false; // already refused in this recovery: one attempt, one toast
        Long again = asideRefused.get(dest.getPath());
        if (!force && again != null && again > System.currentTimeMillis()) return false;
        String there = parsedName(dest.getPath());
        App a = there == null || there.equals(pkg) ? add(dest.getPath(), true) : null;
        if (a != null && pkg.equals(a.pkg)) { asideRefused.remove(dest.getPath()); return true; }
        asideRefused.put(dest.getPath(), System.currentTimeMillis() + 60000);
        return false;
    }
    /** Which package a ".place-..." backup belongs to, from its state or libraries aside. Null when neither is there. */
    private static String asidePkg(String tag, File[] states, File[] libs) {
        for (File[] dir : new File[][] { states, libs }) if (dir != null) for (File f : dir) if (f.getName().endsWith(tag) && f.getName().length() > tag.length()) return f.getName().substring(0, f.getName().length() - tag.length());
        return null;
    }
    /**
     * Backups a failed install had to leave aside -- the old app, its state
     * and libraries, or what occupied the place -- go back once what
     * stranded in their place is gone, on a later lookup or install, in
     * this run or a later one. While the stranded place is still there it
     * is returned as blocked: it is not an installed app, and nothing may
     * be installed over it while the old app waits aside.
     */
    private static java.util.Set<String> recoverAside(boolean force) {
        synchronized (recovering) {
            File stateDir = new File("/data/system/state"), libDir = new File("/data/app-lib");
            long stamp = Bundles.IN.lastModified() ^ stateDir.lastModified() * 31 ^ libDir.lastModified() * 131;
            if (!force && asideCached && stamp == asideStamp) return new java.util.HashSet<>(asideBlocked);
            java.util.Set<String> blocked = new java.util.HashSet<>(), oldTags = new java.util.HashSet<>(), handledTags = new java.util.HashSet<>(), triedRecord = new java.util.HashSet<>();
            File[] in = Bundles.IN.listFiles(), states = stateDir.listFiles(), libs = libDir.listFiles();
            if (in != null) for (File bak : in) if (bak.getName().startsWith(".place-") && bak.getName().endsWith("-old")) {
                String tag = bak.getName().substring(0, bak.getName().length() - "-old".length()); oldTags.add(tag);
                String pkg = asidePkg(tag, states, libs); if (pkg == null) pkg = parsedName(bak.getPath());
                if (pkg == null) { android.util.Log.e("tinydroid", "cannot tell whose backup " + bak + " is; kept aside"); continue; }
                File dest = new File(Bundles.IN, bak.isDirectory() ? pkg : pkg + ".apk");
                if (dest.exists()) { blocked.add(dest.getPath()); unknown.put("\0" + dest.getPath(), dest.getPath()); continue; }
                if (!restore(bak, dest, "app " + pkg)) { blocked.add(dest.getPath()); unknown.put("\0" + dest.getPath(), dest.getPath()); continue; }
                handledTags.add(tag);
                // Its record is written from the restored bytes before its
                // state and libraries go back: recording clears a
                // duplicate's state, and that must not be the restored one.
                // A recording that is refused is not a restoration: the
                // place stays blocked and unknown, the state and
                // libraries stay aside whole, and nothing is logged as
                // restored. recordAside retries the recording later;
                // handledTags only keeps this call's retry loops below
                // from restoring the data under an unrecorded app.
                if (!recordAside(dest, pkg, force, triedRecord)) {
                    blocked.add(dest.getPath());
                    unknown.put("\0" + dest.getPath(), dest.getPath());
                    android.util.Log.e("tinydroid", "restored app " + pkg + " at " + dest + " cannot be recorded; it stays blocked and its state and libraries stay aside");
                    continue;
                }
                File bakState = new File(state(pkg).getPath() + tag), bakLib = new File("/data/app-lib/" + pkg + tag);
                // The app is available again only once its state and
                // libraries are back, or were genuinely not aside. A
                // restore that fails, or a destination that is there
                // meanwhile, keeps the aside copy and the block: the
                // retry below then has something whole to restore, and
                // no lookup or install treats the app as present
                // without its data meanwhile.
                boolean dataBack = restoreData(bakState, state(pkg), "state of " + pkg);
                dataBack &= restoreData(bakLib, new File("/data/app-lib/" + pkg), "libraries of " + pkg);
                if (dataBack) {
                    unknown.remove("\0" + dest.getPath());
                    android.util.Log.w("tinydroid", "restored old app " + pkg + " to " + dest + " from aside backup");
                } else {
                    blocked.add(dest.getPath());
                    unknown.put("\0" + dest.getPath(), dest.getPath());
                    android.util.Log.e("tinydroid", "old app " + pkg + " is back at " + dest + " but its state or libraries are still aside; it stays blocked until they can be restored");
                }
            }
            if (in != null) for (File bak : in) if (bak.getName().startsWith(".place-") && bak.getName().endsWith("-occupant")) {
                String tag = bak.getName().substring(0, bak.getName().length() - "-occupant".length());
                if (oldTags.contains(tag)) continue; // the old app wins its place; the occupant stays aside, as logged when it stranded
                String pkg = asidePkg(tag, states, libs); if (pkg == null) pkg = parsedName(bak.getPath());
                if (pkg == null) { android.util.Log.e("tinydroid", "cannot tell whose occupant backup " + bak + " is; kept aside"); continue; }
                File dest = new File(Bundles.IN, bak.isDirectory() ? pkg : pkg + ".apk");
                if (dest.exists()) continue; // what is there may be the stranded app or the restored old one; the occupant stays aside, as logged when it stranded
                if (restore(bak, dest, "occupant of " + pkg)) {
                    // Its record comes back with it, from aside or
                    // rebuilt: the record at the place describes the
                    // failed app that overwrote it, not the occupant.
                    occupantRecord(tag, dest);
                    unknown.remove("\0" + dest.getPath());
                    android.util.Log.w("tinydroid", "restored occupant of " + pkg + " to " + dest + " from aside backup");
                } else { blocked.add(dest.getPath()); unknown.put("\0" + dest.getPath(), dest.getPath()); }
            }
            // A restored backup whose recording was refused, with no
            // state or libraries aside for the retry loops below to
            // meet: the place stays blocked and unknown until the
            // recording lands, however the directories' times stand.
            for (String path : new ArrayList<>(asideRefused.keySet())) {
                File dest = new File(path);
                if (!dest.exists()) { asideRefused.remove(path); continue; }
                String name = dest.getName(), pkg = name.endsWith(".apk") ? name.substring(0, name.length() - ".apk".length()) : name;
                if (recordAside(dest, pkg, force, triedRecord)) { if (!dataAside(pkg)) unknown.remove("\0" + path); }
                else { blocked.add(path); unknown.put("\0" + path, path); }
            }
            // State or libraries aside whose app backup already went back:
            // the retry for a restore that failed, or whose destination
            // was there, when the app itself was recovered. A destination
            // that is still there is not skipped silently: the aside copy
            // stays whole, the app stays blocked and unknown, and only a
            // restore that lands (or no backup at all) clears that.
            if (states != null) for (File bak : states) {
                int at = bak.getName().indexOf(".place-"); if (at <= 0) continue;
                String pkg = bak.getName().substring(0, at), tag = bak.getName().substring(at);
                if (!bak.exists() || handledTags.contains(tag) || new File(Bundles.IN, tag + "-old").exists()) continue;
                File dest = new File(Bundles.IN, pkg); if (!dest.exists()) dest = new File(Bundles.IN, pkg + ".apk");
                // Data goes back only under a recorded app: under a
                // refused one it stays aside, blocked and unknown,
                // until the recording lands (recordAside retries it).
                if (dest.exists() && !recordAside(dest, pkg, force, triedRecord)) { blocked.add(dest.getPath()); unknown.put("\0" + dest.getPath(), dest.getPath()); continue; }
                if (restoreData(bak, state(pkg), "state of " + pkg)) { if (!dataAside(pkg)) unknown.remove("\0" + dest.getPath()); }
                else { blocked.add(dest.getPath()); unknown.put("\0" + dest.getPath(), dest.getPath()); }
            }
            if (libs != null) for (File bak : libs) {
                int at = bak.getName().indexOf(".place-"); if (at <= 0) continue;
                String pkg = bak.getName().substring(0, at), tag = bak.getName().substring(at);
                if (!bak.exists() || handledTags.contains(tag) || new File(Bundles.IN, tag + "-old").exists()) continue;
                File dest = new File(Bundles.IN, pkg); if (!dest.exists()) dest = new File(Bundles.IN, pkg + ".apk");
                if (dest.exists() && !recordAside(dest, pkg, force, triedRecord)) { blocked.add(dest.getPath()); unknown.put("\0" + dest.getPath(), dest.getPath()); continue; }
                if (restoreData(bak, new File("/data/app-lib/" + pkg), "libraries of " + pkg)) { if (!dataAside(pkg)) unknown.remove("\0" + dest.getPath()); }
                else { blocked.add(dest.getPath()); unknown.put("\0" + dest.getPath(), dest.getPath()); }
            }
            asideStamp = Bundles.IN.lastModified() ^ stateDir.lastModified() * 31 ^ libDir.lastModified() * 131;
            // The stamp is cached only when recovery finished: while
            // anything is blocked -- a restore that failed, a recording
            // refused -- a later lookup retries it even when no
            // directory time has moved, instead of answering the
            // cached blocked set forever. A refused recording is
            // throttled in recordAside, so retrying is not re-toasting.
            asideCached = blocked.isEmpty();
            asideBlocked = blocked;
            return new java.util.HashSet<>(blocked);
        }
    }
    private static App placeOne(File apk, String pkg, String from) {
        App old = find(pkg);
        boolean parts = apk.isDirectory();
        File to = new File(Bundles.IN, parts ? pkg : pkg + ".apk");
        // A stranded place with the old app still aside is not installable
        // over: it clears, the backup is restored, and only then may a
        // new version take the place.
        if (recoverAside(true).contains(to.getPath())) return null;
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
                // A null-path entry has no stamp to differ from: it never
                // expires by mismatch, only by the file itself parsing as
                // a different package below.
                boolean nullKey = u.getKey().startsWith("\0");
                if (!nullKey && now != null && !u.getKey().equals(now)) { unknown.remove(u.getKey()); continue; }
                String name = nullKey || now == null ? null : names.get(u.getKey());
                // A name cached under the null-path key may be for bytes
                // since replaced, and a real-stamp entry may have no name
                // at all: ask the file itself before letting it clear, or
                // block, this install. A matching stamp needs no asking.
                if (name == null) name = parsedName(u.getValue());
                if (name != null && !name.equals(pkg)) { unknown.remove(u.getKey()); if (now != null) names.put(now, name); continue; }
                if ((name == null || name.equals(pkg)) && fresh().contains(u.getValue())) return null;
            }
        }
        // What already sits at this package's place but is not the old app
        // is never simply overwritten: an occupant that is another
        // package is refused outright, and a stale or unresolved one is backed
        // up with the old app below and restored on failure, so the place
        // ends holding exactly the staged app or exactly what was there.
        boolean occupant = to.exists() && (old == null || !old.file.equals(to.getPath()));
        if (occupant) { String there = parsedName(to.getPath()); if (there != null && !there.equals(pkg)) { android.util.Log.e("tinydroid", "not installing " + pkg + " over " + there + " at " + to); return null; } }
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
        File bakState = new File(state(pkg).getPath() + tag), bakLib = new File("/data/app-lib/" + pkg + tag), bakFile = new File(Bundles.IN, tag + "-old"), bakOccupant = new File(Bundles.IN, tag + "-occupant");
        java.util.Set<String> unreadable = new java.util.HashSet<>(), occUnreadable = new java.util.HashSet<>(), destUnreadable = new java.util.HashSet<>();
        java.util.Map<String, byte[]> record = old == null ? new java.util.HashMap<>() : snapshot(old.file, unreadable);
        java.util.Map<String, byte[]> occRecord = occupant ? snapshot(to.getPath(), occUnreadable) : new java.util.HashMap<>();
        // The destination's record is snapshotted always, first install
        // included: recording the new app writes its icon and filters
        // before it can fail, and rollback must restore what was at the
        // place or remove what the failed attempt wrote, never leave a
        // record describing an app that is not there. Where the old app
        // or the occupant already is the destination, their snapshot is
        // that record.
        java.util.Map<String, byte[]> destRecord;
        if (occupant) { destRecord = occRecord; destUnreadable = occUnreadable; }
        else if (old != null && old.file.equals(to.getPath())) { destRecord = record; destUnreadable = unreadable; }
        else destRecord = snapshot(to.getPath(), destUnreadable);
        // The occupant's record also goes aside on disk, before recording
        // overwrites it: if the occupant cannot come back now, a later
        // recovery restores the record with it instead of leaving the
        // failed app's record at its place. Failing to keep it is not
        // fatal: recovery rebuilds it from the occupant's bytes.
        if (occupant && !keepRecordAside(tag, occRecord, occUnreadable)) android.util.Log.e("tinydroid", "occupant record for " + to + " could not be kept aside; recovery will rebuild it");
        boolean stateAside = old == null || moveAside(state(pkg), bakState);
        boolean libAside = old == null || moveAside(new File("/data/app-lib/" + pkg), bakLib);
        boolean fileAside = old == null || Store.move(new File(old.file), bakFile);
        // The occupant goes aside too, whole: a split folder merged with
        // stale parts, or a file overwritten in place, could not be put
        // back when recording the new app then fails.
        boolean occAside = !occupant || Store.move(to, bakOccupant);
        boolean backed = stateAside && libAside && fileAside && occAside;
        boolean moved = false;
        java.util.List<File> inPlace = new ArrayList<>();
        if (backed) {
            // one by one: Windows does not rename a folder as long as somebody reads one of the files in it
            if (parts) { to.mkdirs(); moved = true; for (String x : Bundles.parts(stage.getPath())) { File f = new File(x); if (!Store.move(f, new File(to, f.getName()))) { moved = false; break; } inPlace.add(new File(to, f.getName())); } }
            else moved = Store.move(stage, to);
            if (moved) to.setLastModified(System.currentTimeMillis());
        }
        App a = moved ? add(to.getPath(), true) : null; // placed: this caller owns rollback, add() must not delete it
        if (a == null) {
            // Only what this attempt displaced may be deleted. Backed up
            // whole, the place was emptied of the old app and of any
            // occupant, so what is there now is this attempt's; when a
            // backup move failed, what is there may still be theirs.
            boolean ours = backed;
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
            // A bundle is quarantined whole: the parts that did go back
            // to the stage join the stranded ones there, rather than
            // returning to the source without them and leaving a retry
            // silently incomplete.
            File stranded = new File(Bundles.IN, tag + "-stranded");
            boolean clear = returned, quarantined = false;
            if (!returned) {
                if (moved && !parts) {
                    quarantined = !to.exists() || Store.move(to, stranded);
                    clear = quarantined;
                    if (quarantined && stranded.exists()) android.util.Log.e("tinydroid", "new app could not go back to " + apk + "; kept whole at " + stranded);
                } else {
                    stranded.mkdirs();
                    quarantined = true;
                    for (File x : inPlace) if (x.exists()) quarantined &= Store.move(x, new File(stranded, x.getName()));
                    File[] rest = stage.listFiles();
                    if (rest != null) for (File x : rest) quarantined &= Store.move(x, new File(stranded, x.getName()));
                    clear = true;
                    for (File x : inPlace) if (x.exists()) clear = false;
                    if (quarantined) android.util.Log.e("tinydroid", "new app could not go back to " + apk + "; whole bundle kept at " + stranded + ", source is incomplete until it is moved back");
                    else android.util.Log.e("tinydroid", "new app bundle could not be kept together; parts are at " + to + ", " + stage + " and " + stranded);
                }
                if (!clear) android.util.Log.e("tinydroid", "new app could not go back to " + apk + " or aside to " + stranded + "; kept at " + to);
            }
            if (ours && clear) rm(to);
            // A bundle that did not return whole is never unstaged in
            // part: what is in the stage stays with its quarantine.
            if (parts && !returned) { String[] left = stage.list(); if (left == null || left.length == 0) rm(stage); }
            else unstage(apk, stage, parts);
            // Stranded at `to`, the new app may be this package as far as
            // any later install can tell: it must not assume absence.
            // Keyed by stamp where one can be had, so the entry stands
            // while those exact bytes are there and only then.
            if (!clear) { String stamp = stamp(to.getPath(), new File(Bundles.base(to.getPath()))); unknown.put(stamp != null ? stamp : "\0" + to.getPath(), to.getPath()); }
            // The destination's record goes back to what it was, or
            // goes away where there was none: a failed first install
            // that wrote an icon and filters before failing leaves no
            // record behind. Stranded at `to`, neither the snapshot
            // (which describes what was displaced) nor the partial
            // record the failed attempt wrote may describe the bytes
            // that are there, so the record is dropped -- except a
            // part that was unreadable before, which is left in place
            // as snapshot() promised -- and a lookup parses the
            // stranded app afresh. The old app's and occupant's own
            // records are restored below, or kept aside with them.
            if (clear) restoreRecord(to.getPath(), destRecord, destUnreadable);
            else for (String ext : RECORD) if (!destUnreadable.contains(ext)) new File(DIR, key(to.getPath()) + ext).delete();
            if (old != null) {
                // Restoring the old backup into a `to` that still holds
                // stranded parts of the new app would merge the two into
                // one mixed installation. Keep the backup aside -- app,
                // state and libraries, with the record left unwritten --
                // until the stranded place is cleared; a later lookup or
                // install then restores it whole (recoverAside), and the
                // unknown entry keyed by the old file blocks assuming
                // this package is absent meanwhile.
                boolean mixed = !clear && fileAside && old.file.equals(to.getPath());
                if (mixed) {
                    unknown.put("\0" + old.file, old.file);
                    android.util.Log.e("tinydroid", "old app " + pkg + " not restored into mixed " + to + "; backups kept aside at " + bakFile + ", " + bakState + " and " + bakLib + " until it is cleared");
                } else {
                    boolean back = true;
                    if (fileAside) back &= restore(bakFile, new File(old.file), "app " + pkg);
                    if (stateAside) back &= restore(bakState, state(pkg), "state of " + pkg);
                    if (libAside) back &= restore(bakLib, new File("/data/app-lib/" + pkg), "libraries of " + pkg);
                    restoreRecord(old.file, record, unreadable);
                    // Not back whole: no later install may assume this package
                    // is absent while its backup waits to be restored.
                    if (!back) unknown.put("\0" + old.file, old.file);
                }
            }
            if (occupant) {
                if (occAside && clear) {
                    if (restore(bakOccupant, to, "occupant of " + pkg)) { restoreRecord(to.getPath(), occRecord, occUnreadable); rm(occRecordFile(tag)); }
                    else { unknown.put("\0" + to.getPath(), to.getPath()); android.util.Log.e("tinydroid", "occupant of " + pkg + " kept aside at " + bakOccupant + " with its record at " + occRecordFile(tag) + " until it can be restored"); }
                }
                else if (occAside) { unknown.put("\0" + to.getPath(), to.getPath()); android.util.Log.e("tinydroid", "occupant of " + pkg + " kept aside at " + bakOccupant + " with its record at " + occRecordFile(tag) + " until stranded " + to + " is cleared"); }
                else {
                    // The occupant never left its place, so its record
                    // was never overwritten and the aside copy of it
                    // has nothing to restore.
                    rm(occRecordFile(tag));
                    if (bakOccupant.exists() && !to.exists()) restore(bakOccupant, to, "occupant of " + pkg);
                    else if (bakOccupant.exists()) android.util.Log.e("tinydroid", "partial occupant copy kept at " + bakOccupant + "; occupant still at " + to);
                }
            }
            return null;
        }
        rm(stage);
        rm(bakOccupant);
        rm(occRecordFile(tag));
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
    static String arrive(String file) { return arrive(file, true); }
    /** `remove`: a refused file goes, as a fresh arrival may; a placed file is its caller's to roll back, so it stays. */
    private static String arrive(String file, boolean remove) {
        File f = new File(file);
        if (!file.startsWith("/data/app/") || load(f) != null || lent(f)) return null;
        String pkg;
        try { pkg = new PackageParser().parsePackage(f, 0).packageName; } catch (PackageParser.PackageParserException e) { return null; }
        String why = Bundles.fits(file) ? null : tr("This app only has code for other processors, not for arm64-v8a.");
        // Judged here, removed in add() only once the new app is recorded:
        // deleting the old one first would lose it to any later failure.
        for (App a : list()) if (why == null && a.pkg.equals(pkg) && !a.file.equals(file) && other(file, a)) why = tr("Its signature doesn't match the {0} that is already installed.", a.label);
        if (why == null) return null;
        if (remove) rm(f);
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
    public static App add(String file) { return add(file, false); }
    /**
     * `placed`: the file was put at its place by a caller that already
     * verified its signer and owns rolling it back (placeOne, recovery of
     * an aside backup), so a refusal here must not delete it. Every other
     * fresh file in /data/app -- dropped there, found by a lookup, scanned
     * by the home screen -- is judged here, fail-closed: without a
     * verified signer it is not recorded as installed, however it arrived.
     * Lent files are for this run only and system apps came with the
     * image; an app already known keeps being reported as it was.
     */
    private static App add(String file, boolean placed) {
        try {
            if (Bundles.named(file)) return Bundles.arrived(file);
            File f = new File(file);
            if (!placed && file.startsWith("/data/app/") && !lent(f) && load(f) == null) {
                byte[][] certs = Sys.certs(Bundles.base(file));
                if (certs == null || certs.length <= 1) { Sys.host("toast 6000 " + tr("Not installed. {0}", tr("Its signature can't be verified, so it will not be installed."))); rm(f); return null; }
            }
            String why = arrive(file, !placed);
            if (why != null) { Sys.host("toast 6000 " + why); return null; }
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
            if (file.startsWith("/data/app/") && !lent(f)) for (App dup : list()) if (dup.pkg.equals(a.pkg) && !dup.file.equals(file) && other(file, dup)) { Sys.host("toast 6000 " + tr("Not installed. {0}", tr("Its signature doesn't match the {0} that is already installed.", dup.label))); if (!placed) rm(f); return null; }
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
    static void lost(String file) { for (String e : RECORD) new File(DIR, key(file) + e).delete(); }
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

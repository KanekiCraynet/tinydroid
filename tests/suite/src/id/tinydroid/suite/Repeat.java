package id.tinydroid.suite;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;

/**
 * Starts itself again in the ways that apps have found for it, and says whether it is in a new process then:
 * am start -n id.tinydroid.suite/.Repeat --es cara alone|phoenix|antar, as tests/repeat.sh does.
 */
public class Repeat extends Activity {
    private static int seen;
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        String how = getIntent().getStringExtra("cara");
        Log.i("Repeat", (how == null ? "back" : how) + " " + seen++ + (b == null ? "" : " with keadaan"));
        if (how == null) return;
        Intent again = new Intent(this, Repeat.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        if (how.equals("alone")) { startActivity(again); System.exit(0); }
        startActivity(new Intent(this, Phoenix.class).putExtra("cara", how).putExtra("pid", Process.myPid()).putExtra("lagi", again));
    }

    /** Lives in another process, from where it starts the app again. */
    public static class Phoenix extends Activity {
        @Override protected void onCreate(Bundle b) {
            super.onCreate(b);
            boolean kill = getIntent().getStringExtra("cara").equals("phoenix");
            if (kill) Process.killProcess(getIntent().getIntExtra("pid", -1));
            startActivity(getIntent().<Intent>getParcelableExtra("lagi"));
            finish();
            if (kill) Runtime.getRuntime().exit(0);
        }
        @Override protected void onDestroy() { super.onDestroy(); Process.killProcess(Process.myPid()); }
    }

    /** Keeps something that cannot be read again, beside other things: tests/leave.sh. */
    public static class Rest extends Activity {
        static class Broken implements android.os.Parcelable {
            @Override public int describeContents() { return 0; }
            @Override public void writeToParcel(android.os.Parcel p, int f) { p.writeInt(7); }
        }
        @Override protected void onCreate(Bundle b) {
            super.onCreate(b);
            if (b == null) { Log.i("Repeat", "rest: new"); return; }
            Bundle in = b.getBundle("in");
            java.util.Map<?, ?> m = (java.util.Map<?, ?>) in.getSerializable("map");
            Log.i("Repeat", "rest: " + b.getInt("n") + " " + b.containsKey("bad") + " " + in.getString("s") + " " + m.get("list") + " " + m.containsKey("bad") + " " + in.containsKey("row") + " " + ends(this));
        }
        @Override protected void onSaveInstanceState(Bundle b) {
            super.onSaveInstanceState(b);
            java.util.HashMap<String, Object> m = new java.util.HashMap<>();
            m.put("list", new java.util.ArrayList<>(java.util.Arrays.asList(1, "two"))); m.put("bad", new java.util.ArrayList<>(java.util.Arrays.asList(1, new Broken())));
            Bundle in = new Bundle();
            in.putString("s", "text"); in.putSerializable("map", m); in.putParcelableArray("row", new android.os.Parcelable[] { new Broken() });
            b.putInt("n", 5); b.putParcelable("bad", new Broken()); b.putBundle("in", in);
        }
    }

    /** One can see through the page above this one: both come back. */
    public static class Below extends Activity {
        @Override protected void onCreate(Bundle b) { super.onCreate(b); Log.i("Repeat", "below: " + (b == null ? "new" : "again")); if (b == null) startActivity(new Intent(this, Above.class)); }
        @Override protected void onStop() { super.onStop(); Log.i("Repeat", "below: stopped"); }
    }
    public static class Above extends Activity {
        @Override protected void onCreate(Bundle b) { super.onCreate(b); Log.i("Repeat", "above: " + (b == null ? "new" : "again")); }
    }

    /** Opens a page in the browser of the computer, or is where that page sends us back to: tests/link.sh. */
    public static class Answer extends Activity {
        @Override protected void onCreate(Bundle b) {
            super.onCreate(b);
            String u = getIntent().getDataString();
            Log.i("Suite", (b == null ? "answer " : "still there ") + u);
            if (u == null && b == null) startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.test/enter?redirect_uri=id.tinydroid.suite:/back")));
        }
    }

    /** Cannot live with what it has kept */
    public static class Fail extends Activity {
        @Override protected void onCreate(Bundle b) { super.onCreate(b); Log.i("Repeat", "falls: " + (b == null ? "new" : "again") + " " + ends(this)); if (b != null) throw new IllegalStateException("nobody has set this"); }
    }

    /** Why the app ended the last times, the last one first: 13 the system ended it, 4 it fell */
    static String ends(Activity a) {
        StringBuilder s = new StringBuilder("ends");
        for (android.app.ApplicationExitInfo x : a.getSystemService(android.app.ActivityManager.class).getHistoricalProcessExitReasons(null, 0, 0)) s.append(' ').append(x.getReason()).append(Math.abs(System.currentTimeMillis() - x.getTimestamp()) < 60_000 ? "" : "?");
        return s.toString();
    }
}

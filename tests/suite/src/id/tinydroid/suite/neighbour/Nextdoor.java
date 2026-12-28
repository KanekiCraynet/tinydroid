package id.tinydroid.suite.neighbour;

import id.tinydroid.suite.Table;

/** In another package than what it extends: it does not override what only that package sees. */
public class Nextdoor extends Table.Base {
    public int own() { return 2; }
    protected int shared() { return 20; }
}

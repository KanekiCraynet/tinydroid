package id.tinydroid.suite;

import java.lang.invoke.*;
import java.nio.*;
import java.util.*;

/** Method handles and VarHandles. The class is found by its name (Other), because it is compiled after the others. */
class Handle implements Runnable {
    interface Greet { default String halo(String n, int k) { return "halo " + n + k + ending(); } String ending(); }
    static class Above { String name() { return "above"; } }
    static class Below extends Above {
        String name() { return "below"; }
        static MethodHandle origin() throws Exception { return MethodHandles.lookup().findSpecial(Above.class, "name", MethodType.methodType(String.class), Below.class); }
    }
    static long jumlah(int a, long b, double c, String d) { return a + b + (long) c + d.length(); }
    static String join(String... s) { return String.join("+", s); }
    static String fail(int n) { throw new IllegalStateException("n" + n); }
    static String tangkap(IllegalStateException e, int n) { return e.getMessage() + n; }
    int angka = 5; long length; short brief; volatile Object thing; static int fixed = 1; static String word = "a";
    static void eq(Object a, Object b) { Suite.eq(a, b); }
    interface T { void run() throws Throwable; }
    static void wrong(Class<?> c, T t) { try { t.run(); } catch (Throwable e) { eq(e.getClass(), c); return; } throw new AssertionError("no " + c); }

    @Override public void run() { try { handles(); vars(); } catch (RuntimeException | Error e) { throw e; } catch (Throwable e) { throw new RuntimeException(e); } }

    void handles() throws Throwable {
        MethodHandles.Lookup l = MethodHandles.lookup();
        MethodHandle j = l.findStatic(Handle.class, "jumlah", MethodType.methodType(long.class, int.class, long.class, double.class, String.class));
        eq((long) j.invokeExact(1, 2L, 3.5, "abcd"), 10L);
        // each argument and the result as another type: wider, in a box, out of one
        eq((Object) j.invoke((short) 1, 2, 3f, (Object) "abcd"), 10L); eq((double) j.invoke((Integer) 1, (Long) 2L, (Double) 3.5, "abcd"), 10.0);
        eq(j.invokeWithArguments(1, 2L, 3.5, "abcd"), 10L); eq(j.invokeWithArguments(Arrays.asList(1, 2L, 3.0, "")), 6L);
        wrong(WrongMethodTypeException.class, () -> { Object o = j.invokeExact(1, 2L, 3.5, "abcd"); }); wrong(WrongMethodTypeException.class, () -> j.invoke(1)); wrong(ClassCastException.class, () -> j.invoke((Object) "x", 2L, 3.5, "abcd")); wrong(NullPointerException.class, () -> j.invoke((Integer) null, 2L, 3.5, "abcd"));
        MethodHandle n = l.findVirtual(Above.class, "name", MethodType.methodType(String.class));
        eq((String) n.invokeExact((Above) new Below()), "below"); eq((String) Below.origin().invoke(new Below()), "above"); eq((String) n.bindTo(new Above()).invokeExact(), "above"); wrong(NullPointerException.class, () -> { String s = (String) n.invokeExact((Above) null); });
        eq((String) l.findConstructor(String.class, MethodType.methodType(void.class, char[].class)).invokeExact("new".toCharArray()), "new");
        eq(((ArrayList<?>) l.findConstructor(ArrayList.class, MethodType.methodType(void.class, Collection.class)).invoke(List.of(1, 2))).size(), 2);
        MethodHandle g = l.findStatic(Handle.class, "join", MethodType.methodType(String.class, String[].class));
        eq((String) g.invoke("a", "b", "c"), "a+b+c"); eq((String) g.invoke(), ""); eq((String) g.asCollector(String[].class, 2).asSpreader(Object[].class, 2).invoke(new Object[] { "x", "y" }), "x+y");
        // handles that the platform builds out of others
        MethodHandle c = l.findVirtual(String.class, "concat", MethodType.methodType(String.class, String.class));
        eq((String) MethodHandles.insertArguments(j.asType(MethodType.methodType(Object.class, int.class, long.class, double.class, String.class)), 1, 5L).invoke(1, 1.0, "z").toString(), "8");
        eq((String) MethodHandles.permuteArguments(c, MethodType.methodType(String.class, String.class, String.class), 1, 0).invokeExact("a", "b"), "ba"); eq((String) MethodHandles.dropArguments(c, 0, long.class, Object.class).invokeExact(1L, (Object) this, "a", "b"), "ab");
        MethodHandle len = l.findVirtual(String.class, "length", MethodType.methodType(int.class)); eq((int) MethodHandles.filterReturnValue(c, len).invokeExact("ab", "c"), 3);
        MethodHandle fail = l.findStatic(Handle.class, "fail", MethodType.methodType(String.class, int.class)), empty = l.findVirtual(String.class, "isEmpty", MethodType.methodType(boolean.class));
        eq((String) MethodHandles.catchException(fail, IllegalStateException.class, l.findStatic(Handle.class, "tangkap", MethodType.methodType(String.class, IllegalStateException.class, int.class))).invokeExact(4), "n44");
        MethodHandle w = MethodHandles.guardWithTest(empty, MethodHandles.dropArguments(MethodHandles.constant(String.class, "nihil"), 0, String.class), MethodHandles.identity(String.class)); eq((String) w.invokeExact(""), "nihil"); eq((String) w.invokeExact("fill"), "fill");
        try { fail.invoke(3); eq(1, 2); } catch (IllegalStateException e) { eq(e.getMessage(), "n3"); eq(e.getStackTrace()[0].getMethodName(), "fail"); }
        // fields, and elements of arrays
        MethodHandle a = l.findGetter(Handle.class, "angka", int.class), b = l.findSetter(Handle.class, "angka", int.class); b.invokeExact(this, 77); eq((int) a.invokeExact(this), 77); eq((long) a.invoke(this), 77L);
        l.findStaticSetter(Handle.class, "word", String.class).invokeExact("b"); eq((String) l.findStaticGetter(Handle.class, "word", String.class).invokeExact(), "b");
        long[] x = { 1, 2 }; MethodHandles.arrayElementSetter(long[].class).invokeExact(x, 1, 9L); eq((long) MethodHandles.arrayElementGetter(long[].class).invokeExact(x, 1), 9L);
        // what libraries for the network do with interfaces: the body that an interface has itself, for an object that a proxy stands for
        java.lang.reflect.Method m = Greet.class.getMethod("halo", String.class, int.class); java.lang.reflect.Constructor<MethodHandles.Lookup> k = MethodHandles.Lookup.class.getDeclaredConstructor(Class.class, int.class); k.setAccessible(true);
        Greet s = (Greet) java.lang.reflect.Proxy.newProxyInstance(Greet.class.getClassLoader(), new Class<?>[] { Greet.class }, (p, y, z) -> y.isDefault() ? k.newInstance(Greet.class, -1).unreflectSpecial(y, Greet.class).bindTo(p).invokeWithArguments(z) : "!");
        eq(s.halo("world", 3), "halo world3!"); eq(l.revealDirect(n).getName(), "name"); eq(l.revealDirect(a).reflectAs(java.lang.reflect.Field.class, l).getName(), "angka"); eq(n.type().toString(), "(Above)String");
        for (int i = 0; i < 20000; i++) if ((long) j.invokeExact(i, 2L, 0.0, "") != i + 2) throw new AssertionError(i);
    }

    void vars() throws Throwable {
        MethodHandles.Lookup l = MethodHandles.lookup();
        VarHandle i = l.findVarHandle(Handle.class, "angka", int.class), g = l.findVarHandle(Handle.class, "length", long.class), p = l.findVarHandle(Handle.class, "brief", short.class), o = l.findVarHandle(Handle.class, "thing", Object.class), t = l.findStaticVarHandle(Handle.class, "fixed", int.class);
        i.set(this, 5); eq((int) i.getVolatile(this), 5); eq(i.compareAndSet(this, 5, 6), true); eq(i.compareAndSet(this, 5, 7), false); eq((int) i.compareAndExchange(this, 6, 8), 6); eq((int) i.getAndAdd(this, 2), 8); eq((int) i.getAndBitwiseOr(this, 5), 10); eq((int) i.getAndSet(this, 1), 15); eq(angka, 1);
        g.setRelease(this, 1L << 40); eq((long) g.getAndAdd(this, 1L), 1L << 40); eq(g.weakCompareAndSetPlain(this, length, -1L), true); eq((long) g.getAcquire(this), -1L); g.setOpaque(this, 3); eq(length, 3L);
        p.set(this, (short) -1); eq((short) p.getAndAdd(this, (short) -32768), (short) -1); eq(brief, (short) 32767); eq((int) (short) p.get(this), 32767);
        o.set(this, "one"); eq(o.compareAndSet(this, "one", (Object) "two"), true); eq(o.getAndSet(this, null), "two"); eq(thing, null); wrong(UnsupportedOperationException.class, () -> o.getAndAdd(this, "x")); wrong(NullPointerException.class, () -> i.set((Handle) null, 1));
        t.set(4); eq((int) t.getAndBitwiseXor(1), 4); eq(fixed, 5);
        VarHandle a = MethodHandles.arrayElementVarHandle(String[].class), n = MethodHandles.arrayElementVarHandle(long[].class); String[] s = { "a", "b" }; long[] m = new long[5000];
        a.setVolatile(s, 1, "c"); eq((String) a.getVolatile(s, 1), "c"); eq(a.compareAndSet(s, 0, "a", "z"), true); eq(s[0], "z"); n.setRelease(m, 4999, 7L); eq((long) n.getAndAdd(m, 4999, 1L), 7L); eq(m[4999], 8L); wrong(ArrayIndexOutOfBoundsException.class, () -> a.get(s, 2));
        for (ByteOrder r : new ByteOrder[] { ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN }) {
            byte[] b = new byte[16]; VarHandle v = MethodHandles.byteArrayViewVarHandle(int[].class, r), w = MethodHandles.byteBufferViewVarHandle(short[].class, r); v.set(b, 3, 0x01020304); eq(ByteBuffer.wrap(b).order(r).getInt(3), 0x01020304); eq((int) v.get(b, 3), 0x01020304); wrong(IndexOutOfBoundsException.class, () -> v.get(b, 13)); wrong(IllegalStateException.class, () -> v.getVolatile(b, 3));
            for (ByteBuffer q : new ByteBuffer[] { ByteBuffer.wrap(b), ByteBuffer.allocateDirect(16) }) { w.set(q, 2, (short) -2); eq((short) w.get(q, 2), (short) -2); eq(q.order(r).getShort(2), (short) -2); wrong(ReadOnlyBufferException.class, () -> w.set(q.asReadOnlyBuffer(), 2, (short) 1)); }
        }
        eq((int) MethodHandles.varHandleExactInvoker(VarHandle.AccessMode.GET, i.accessModeType(VarHandle.AccessMode.GET)).invokeExact(i, this), 1); eq((int) i.toMethodHandle(VarHandle.AccessMode.GET_VOLATILE).invoke(this), 1);
        // sixteen threads that count together
        i.set(this, 0); Thread[] h = new Thread[16]; for (int k = 0; k < 16; k++) (h[k] = new Thread(() -> { for (int x = 0; x < 2000; x++) { int y; do y = (int) i.getVolatile(this); while (!i.compareAndSet(this, y, y + 1)); } })).start(); for (Thread x : h) x.join(); eq(angka, 32000);
    }
}

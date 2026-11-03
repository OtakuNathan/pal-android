package dev.pal.android;

/** Test-only shell entry point. Never shipped in the app or exposed over RPC. */
public final class WorkspaceSleepProbe {
    public static void main(String[] args) throws Exception {
        int uid=(Integer)Class.forName("android.os.Process").getMethod("myUid").invoke(null);
        if(uid!=2000 || args.length!=1) throw new IllegalArgumentException();
        int display=Integer.parseInt(args[0]);
        if(display<=0) throw new IllegalArgumentException("Only a background display may sleep");
        Object binder=Class.forName("android.os.ServiceManager").getMethod("getService",String.class).invoke(null,"power");
        Object power=Class.forName("android.os.IPowerManager$Stub").getMethod("asInterface",Class.forName("android.os.IBinder")).invoke(null,binder);
        long now=(Long)Class.forName("android.os.SystemClock").getMethod("uptimeMillis").invoke(null);
        Class.forName("android.os.IPowerManager").getMethod("goToSleepWithDisplayId",int.class,long.class,int.class,int.class)
            .invoke(power,display,now,0,0);
        System.out.println("WORKSPACE_ASLEEP");
    }
}

package dev.pal.android;

/** Test-only shell entry point. Never shipped in the app or exposed over RPC. */
public final class WorkspaceSleepProbe {
    public static void main(String[] args) throws Exception {
        if(android.os.Process.myUid()!=2000 || args.length!=1) throw new IllegalArgumentException();
        int display=Integer.parseInt(args[0]);
        if(display<=0) throw new IllegalArgumentException("Only a background display may sleep");
        Object binder=Class.forName("android.os.ServiceManager").getMethod("getService",String.class).invoke(null,"power");
        Object power=Class.forName("android.os.IPowerManager$Stub").getMethod("asInterface",android.os.IBinder.class).invoke(null,binder);
        power.getClass().getMethod("goToSleepWithDisplayId",int.class,long.class,int.class,int.class)
            .invoke(power,display,android.os.SystemClock.uptimeMillis(),0,0);
        System.out.println("WORKSPACE_ASLEEP");
    }
}

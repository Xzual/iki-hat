package dev.ikihat.mobile;

/** Main-thread policy. No passwords or USB handles survive disconnect here. */
final class UsbRetry {
    private static final int[] DELAYS={5,15,30,60};
    private int attempt;
    private long ticket;
    private String target;
    private boolean waiting;
    void arm(String name){
        stop();
        target=name;
    }
    void stop(){ticket++;target=null;waiting=false;attempt=0;}
    boolean waiting(){return waiting;}
    long ticket(){return ticket;}
    boolean valid(long expected){return expected==ticket;}
    String target(){return target;}
    int lost(boolean badKey){
        if(badKey||target==null){stop();return 0;}
        waiting=true;
        int delay=DELAYS[attempt];
        if(attempt<DELAYS.length-1)attempt++;
        return delay;
    }
    void starting(){waiting=false;}
}

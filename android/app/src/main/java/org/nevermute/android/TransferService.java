package org.nevermute.android;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Foreground lifecycle for the shared transfer engine, with an explicit pause action. */
public final class TransferService extends Service {
    private static final String CHANNEL="nevermute-transfers";
    private static final int NOTICE=701;
    private static final String PAUSE="org.nevermute.android.PAUSE_TRANSFERS";
    private static final String FINISH="org.nevermute.android.FINISH_TRANSFERS";
    private static volatile boolean running;
    private static volatile String detail="Preparing transfers";

    public static void begin(Context context,String message) {
        detail=message;Intent intent=new Intent(context,TransferService.class);
        if(Build.VERSION.SDK_INT>=26)context.startForegroundService(intent);else context.startService(intent);
    }
    public static void update(Context context,String message) {
        detail=message;
        if(running){NotificationManager manager=(NotificationManager)context.getSystemService(Context.NOTIFICATION_SERVICE);if(manager!=null)manager.notify(NOTICE,notification(context));}
    }
    public static void finish(Context context) {
        context.stopService(new Intent(context,TransferService.class));
    }

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager manager=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
        if(Build.VERSION.SDK_INT>=26&&manager!=null){NotificationChannel channel=new NotificationChannel(CHANNEL,"Transfers and seeding",NotificationManager.IMPORTANCE_LOW);channel.setDescription("User-initiated NeverMute downloads, publication and seeding");manager.createNotificationChannel(channel);}
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        if(intent!=null&&PAUSE.equals(intent.getAction())){NetworkController.pauseAllGlobal(this,"Paused from the transfer notification");stopSelf();return START_NOT_STICKY;}
        if(intent!=null&&FINISH.equals(intent.getAction())){stopSelf();return START_NOT_STICKY;}
        running=true;
        if(Build.VERSION.SDK_INT>=29)startForeground(NOTICE,notification(this),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(NOTICE,notification(this));
        return START_NOT_STICKY;
    }
    @Override public void onTimeout(int startId,int foregroundServiceType) {
        NetworkController.pauseAllGlobal(this,"Android paused this data-transfer foreground service after its allowed runtime");
        stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();
    }
    @Override public void onDestroy(){running=false;stopForeground(STOP_FOREGROUND_REMOVE);NetworkController.serviceStopped(this);super.onDestroy();}
    @Override public IBinder onBind(Intent intent){return null;}

    private static Notification notification(Context context) {
        Intent open=new Intent(context,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content=PendingIntent.getActivity(context,1,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Intent pause=new Intent(context,TransferService.class).setAction(PAUSE);
        PendingIntent pauseIntent=PendingIntent.getService(context,2,pause,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder=Build.VERSION.SDK_INT>=26?new Notification.Builder(context,CHANNEL):new Notification.Builder(context);
        return builder.setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("NeverMute transfers")
                .setContentText(detail).setStyle(new Notification.BigTextStyle().bigText(detail))
                .setContentIntent(content).setOngoing(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_pause,"Pause all",pauseIntent).build()).build();
    }
}

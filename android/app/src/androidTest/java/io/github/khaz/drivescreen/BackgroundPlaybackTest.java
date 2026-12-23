package io.github.khaz.drivescreen;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.net.Uri;
import android.os.PowerManager;
import android.os.SystemClock;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;

@UnstableApi
@RunWith(AndroidJUnit4.class)
public class BackgroundPlaybackTest {
    private final android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Context context = instrumentation.getTargetContext();
    private void main(Runnable action) { instrumentation.runOnMainSync(action); }
    private void waitFor(BooleanSupplier condition, long timeout) throws Exception {
        long end=SystemClock.elapsedRealtime()+timeout;
        while(SystemClock.elapsedRealtime()<end){if(condition.getAsBoolean())return;Thread.sleep(100);}
        fail("playback condition timed out");
    }
    private File fixture(String name) throws Exception {
        File file=new File(context.getCacheDir(),name);
        try(java.io.InputStream input=instrumentation.getContext().getAssets().open(name);FileOutputStream out=new FileOutputStream(file)){byte[] buffer=new byte[8192];for(int n;(n=input.read(buffer))!=-1;)out.write(buffer,0,n);}
        return file;
    }
    private void shell(String command) throws Exception { try(android.os.ParcelFileDescriptor fd=instrumentation.getUiAutomation().executeShellCommand(command);java.io.FileInputStream input=new java.io.FileInputStream(fd.getFileDescriptor())){byte[] buffer=new byte[1024];while(input.read(buffer)!=-1){}} }
    private boolean foregroundService() {
        ActivityManager manager=(ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE);
        for(ActivityManager.RunningServiceInfo service:manager.getRunningServices(50))if(service.service.getClassName().equals(PlaybackService.class.getName()))return service.foreground;
        return false;
    }
    private void screenshot(String name) throws Exception {
        android.graphics.Bitmap bitmap=instrumentation.getUiAutomation().takeScreenshot();
        if(bitmap==null)return;
        if(android.os.Build.VERSION.SDK_INT>=29){
            android.content.ContentValues values=new android.content.ContentValues();
            values.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,name);
            values.put(android.provider.MediaStore.Images.Media.MIME_TYPE,"image/png");
            values.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH,"Pictures/DriveScreenQA");
            android.net.Uri uri=context.getContentResolver().insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values);
            if(uri!=null)try(java.io.OutputStream out=context.getContentResolver().openOutputStream(uri)){bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);}
            bitmap.recycle();return;
        }
        File directory=new File(context.getExternalFilesDir(null),"qa");directory.mkdirs();
        try(FileOutputStream out=new FileOutputStream(new File(directory,name))){bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);}finally{bitmap.recycle();}
    }
    private void verify(boolean pip) throws Exception {
        AtomicReference<MainActivity> activity=new AtomicReference<>();
        AtomicReference<com.google.common.util.concurrent.ListenableFuture<MediaController>> future=new AtomicReference<>();
        MediaController controller=null;
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            scenario.onActivity(activity::set);
            main(()->future.set(new MediaController.Builder(context,new SessionToken(context,new ComponentName(context,PlaybackService.class))).buildAsync()));
            controller=future.get().get(20,TimeUnit.SECONDS);
            MediaController player=controller;
            List<String> transitions=java.util.Collections.synchronizedList(new ArrayList<>());
            AtomicReference<Throwable> failure=new AtomicReference<>();
            File video=fixture("sample.mp4"),audio=fixture("sample.mp3");
            main(()->{
                player.addListener(new Player.Listener(){@Override public void onMediaItemTransition(MediaItem item,int reason){if(item!=null)transitions.add(item.mediaId);}@Override public void onPlayerError(androidx.media3.common.PlaybackException e){failure.set(e);}});
                player.setRepeatMode(Player.REPEAT_MODE_ALL);
                player.setMediaItems(Arrays.asList(new MediaItem.Builder().setMediaId("fixture-video").setUri(Uri.fromFile(video)).setMimeType("video/mp4").setMediaMetadata(new MediaMetadata.Builder().setTitle("Synthetic video").build()).build(),new MediaItem.Builder().setMediaId("fixture-audio").setUri(Uri.fromFile(audio)).setMimeType("audio/mpeg").setMediaMetadata(new MediaMetadata.Builder().setTitle("Synthetic audio").build()).build()));
                player.prepare();player.play();
            });
            waitFor(()->{AtomicReference<Boolean> ready=new AtomicReference<>(false);main(()->ready.set(player.isPlaying()));return ready.get();},20000);
            screenshot("native-player.png");
            if(pip){
                shell("input keyevent KEYCODE_HOME");
                waitFor(()->{AtomicReference<Boolean> state=new AtomicReference<>(false);main(()->state.set(activity.get().isInPictureInPictureMode()));return state.get();},10000);
                screenshot("native-pip.png");
            }else{
                shell("input keyevent KEYCODE_SLEEP");
                waitFor(()->!((PowerManager)context.getSystemService(Context.POWER_SERVICE)).isInteractive(),5000);
            }
            assertTrue("native media playback is a foreground service",foregroundService());
            waitFor(()->transitions.size()>=3||failure.get()!=null,35000);
            assertNull("synthetic media playback error",failure.get());
            assertEquals(Arrays.asList("fixture-video","fixture-audio","fixture-video"),new ArrayList<>(transitions.subList(0,3)));
            if(!pip)assertFalse("screen stayed off across both file changes",((PowerManager)context.getSystemService(Context.POWER_SERVICE)).isInteractive());
            else {AtomicReference<Boolean> stillPip=new AtomicReference<>(false);main(()->stillPip.set(activity.get().isInPictureInPictureMode()));assertTrue("PiP stayed open across both file changes",stillPip.get());}
            System.out.println("DRIVE_SCREEN_VERIFIED mode="+(pip?"pip":"screen-off")+" transitions=video,audio,video foregroundService=true");
            main(()->{player.stop();player.clearMediaItems();});
        }finally{
            shell("input keyevent KEYCODE_WAKEUP");shell("wm dismiss-keyguard");
            if(controller!=null){MediaController release=controller;main(release::release);}
        }
    }
    @Test public void screenOffKeepsNativeQueuePlayingWithoutBrowser() throws Exception { verify(false); }
    @Test public void nativePipSurvivesMp4ToMp3AndRepeatWrap() throws Exception { verify(true); }
    @Test public void encryptedLoginStorageSurvivesRecreationAndCanBeCleared() throws Exception {
        SessionStore first=new SessionStore(context);
        try {
            first.put("qa-only", "synthetic-session-fixture");
            SessionStore recreated=new SessionStore(context);
            assertEquals("synthetic-session-fixture",recreated.get("qa-only"));
            recreated.put("qa-only", "");
            assertEquals("",first.get("qa-only"));
        } finally { first.put("qa-only", ""); }
    }
}

package org.nevermute.android;

import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.*;
import com.google.gson.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.nevermute.core.Protocol;
import java.io.File;
import java.util.Collections;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static org.junit.Assert.*;

/** Synthetic, emulator-only layout checks; prior selection and display overrides are restored. */
@RunWith(AndroidJUnit4.class)
public class CollapsiblePaneTest {
    private static final long TIMEOUT=15000;
    private static final String SELECTED_TITLE="Pane collapse selected publication";
    private static final String CHANNEL_TITLE="Pane collapse local fixture";
    private UiDevice device;
    private ClientRepository repository;

    @Before public void emulatorOnly() throws Exception {
        Assume.assumeTrue("This suite must never resize or alter a physical phone",Build.HARDWARE.contains("ranchu")||Build.HARDWARE.contains("goldfish")||Build.MODEL.startsWith("sdk")||Build.FINGERPRINT.contains("generic"));
        device=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        repository=ClientRepository.open(context);
        if(Build.VERSION.SDK_INT>=33)device.executeShellCommand("pm grant "+context.getPackageName()+" android.permission.POST_NOTIFICATIONS");
    }

    @Test public void independentPanesPreservePreviewSelectionAndSurvivePhoneResize() throws Exception {
        String oldSize=override(device.executeShellCommand("wm size"));
        String oldDensity=override(device.executeShellCommand("wm density"));
        String oldAutoRotate=device.executeShellCommand("settings get system accelerometer_rotation").trim();
        String oldRotation=device.executeShellCommand("settings get system user_rotation").trim();
        JsonObject savedUi,savedDraft;
        synchronized(repository){savedUi=repository.state.getAsJsonObject("ui").deepCopy();savedDraft=repository.state.getAsJsonObject("draft").deepCopy();}
        File source=new File(repository.context.getCacheDir(),"collapse-fixture-"+UUID.randomUUID());
        String fixtureChannel="";
        try {
            JsonObject network=repository.networks().get(0).getAsJsonObject().getAsJsonObject("config").deepCopy();
            JsonObject identity=Protocol.createIdentity(network,CHANNEL_TITLE,"Synthetic layout fixture; never announced.","local-collapse-fixture-password");
            fixtureChannel=ClientRepository.text(identity,"network_id")+"."+ClientRepository.text(identity,"author_id");
            JsonObject selected=null;
            for(int index=0;index<2;index++) {
                File directory=new File(source,"post-"+index);
                Protocol.preparePackage(directory,network,identity,index,index==0?"Pane collapse root":SELECTED_TITLE,
                        "Local pane test.","This signed fixture is used only for layout validation.",
                        "# Local layout article\n\nThe selected publication must survive every pane toggle and resize.",new JsonArray(),Collections.emptyList());
                selected=repository.importPackage(directory,true);selected.addProperty("sample",true);repository.registerPost(selected);
            }
            String selectedId=ClientRepository.text(selected,"id");
            JsonObject channel=repository.channel(fixtureChannel);channel.addProperty("sample",true);channel.addProperty("cache_mode","all");repository.registerChannel(channel);
            synchronized(repository) {
                JsonObject ui=new JsonObject();ui.addProperty("channel",fixtureChannel);ui.addProperty("post",selectedId);ui.addProperty("page","preview");
                ui.addProperty("preview_weight",.54f);ui.addProperty("posts_weight",.24f);ui.addProperty("channels_weight",.22f);
                repository.state.add("ui",ui);repository.state.add("draft",new JsonObject());repository.save();
            }
            int jobsBefore=repository.jobs().size();
            device.executeShellCommand("settings put system accelerometer_rotation 0");
            device.executeShellCommand("settings put system user_rotation 0");
            resize("1920x1080");
            try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
                assertVisible("Posts pane");assertVisible("Channels pane");
                assertVisible("Collapse posts");assertVisible("Collapse channels");
                int originalWidth=width("Preview pane");
                int originalPostsWidth=width("Posts pane"),originalChannelsWidth=width("Channels pane");
                screenshot("wide-expanded-preview4.png");

                // A repository observer tick during the gesture must not detach this new control.
                Rect button=find(By.desc("Collapse posts")).getVisibleBounds();long down=SystemClock.uptimeMillis();
                inject(MotionEvent.ACTION_DOWN,down,button.centerX(),button.centerY());
                try{repository.save();SystemClock.sleep(1100);}finally{inject(MotionEvent.ACTION_UP,down,button.centerX(),button.centerY());}
                assertCollapsed("posts");assertExpanded("channels");
                assertEquals("Collapsing posts must preserve the expanded channels width",originalChannelsWidth,width("Channels pane"),3);
                int noPostsWidth=width("Preview pane");assertTrue("Collapsing posts must enlarge the preview",noPostsWidth>originalWidth+20);
                assertSelected(selectedId,fixtureChannel);

                clickDescription("Collapse channels");
                assertCollapsed("posts");assertCollapsed("channels");
                int previewOnlyWidth=width("Preview pane");assertTrue("Collapsing channels must also enlarge the preview",previewOnlyWidth>noPostsWidth+20);
                screenshot("wide-collapsed-preview4.png");

                clickDescription("Expand posts");
                assertExpanded("posts");assertCollapsed("channels");
                assertEquals("Reopening posts must restore its width independently of channels",originalPostsWidth,width("Posts pane"),3);
                assertTrue("Expanding posts must leave room for its list",width("Preview pane")<previewOnlyWidth-20);
                clickDescription("Expand channels");
                assertExpanded("posts");assertExpanded("channels");
                assertEquals("Restoring both panes must restore the original preview width",originalWidth,width("Preview pane"),3);
                assertWeights();assertSelected(selectedId,fixtureChannel);

                clickDescription("Collapse posts");clickDescription("Collapse channels");
                scenario.recreate();
                assertCollapsed("posts");assertCollapsed("channels");
                assertSelected(selectedId,fixtureChannel);assertWeights();

                resize("540x960");
                assertVisible("Preview pane");assertGone("Expand posts");assertGone("Expand channels");
                clickText("← Posts");assertVisible("Posts pane");assertGone("Preview pane");
                clickText("Channels");assertVisible("Channels pane");assertGone("Posts pane");
                clickText(CHANNEL_TITLE);assertVisible("Posts pane");
                clickText(SELECTED_TITLE);assertVisible("Preview pane");assertSelected(selectedId,fixtureChannel);

                resize("1920x1080");
                assertCollapsed("posts");assertCollapsed("channels");
                assertSelected(selectedId,fixtureChannel);assertWeights();
                clickDescription("Expand channels");assertExpanded("channels");assertCollapsed("posts");
                clickDescription("Expand posts");assertExpanded("posts");assertExpanded("channels");
                assertEquals("Phone navigation must retain the previous expanded proportions",originalWidth,width("Preview pane"),3);
                assertEquals("Pane navigation must not queue network work",jobsBefore,repository.jobs().size());
            }
        } finally {
            try {
                synchronized(repository) {
                    JsonArray channels=new JsonArray(),posts=new JsonArray();
                    for(JsonElement entry:repository.channels())if(!fixtureChannel.equals(ClientRepository.text(entry.getAsJsonObject(),"id")))channels.add(entry);
                    for(JsonElement entry:repository.posts()) {
                        JsonObject post=entry.getAsJsonObject();
                        if(!fixtureChannel.isEmpty()&&fixtureChannel.equals(ClientRepository.text(post,"channel_id"))) {
                            File path=repository.packageDir(post);
                            if(path.getCanonicalPath().startsWith(repository.packagesDir.getCanonicalPath()+File.separator))CacheManager.removeTree(path);
                        } else posts.add(entry);
                    }
                    repository.state.add("channels",channels);repository.state.add("posts",posts);
                    repository.state.add("ui",savedUi);repository.state.add("draft",savedDraft);repository.save();
                }
                if(source.getCanonicalPath().startsWith(repository.context.getCacheDir().getCanonicalPath()+File.separator))CacheManager.removeTree(source);
            } finally {
                try{device.executeShellCommand("wm size "+(oldSize==null?"reset":oldSize));}
                finally {
                    try{device.executeShellCommand("wm density "+(oldDensity==null?"reset":oldDensity));}
                    finally {
                        try{restoreSetting("user_rotation",oldRotation);}
                        finally{restoreSetting("accelerometer_rotation",oldAutoRotate);}
                    }
                }
            }
        }
    }

    private void resize(String size) throws Exception {device.executeShellCommand("wm density 160");device.executeShellCommand("wm size "+size);device.waitForIdle();}
    private void screenshot(String name){File directory=repository.context.getExternalFilesDir(null);assertNotNull(directory);assertTrue("Cannot save synthetic pane screenshot",device.takeScreenshot(new File(directory,name)));}
    private void restoreSetting(String name,String value) throws Exception {device.executeShellCommand(value.matches("[0-9]+")?"settings put system "+name+" "+value:"settings delete system "+name);}
    private static String override(String output){Matcher match=Pattern.compile("(?m)^Override (?:size|density):\\s*([0-9x]+)\\s*$").matcher(output);return match.find()?match.group(1):null;}
    private UiObject2 find(BySelector selector){UiObject2 result=device.wait(Until.findObject(selector),TIMEOUT);assertNotNull("Missing UI: "+selector,result);return result;}
    private void assertVisible(String description){assertNotNull(find(By.desc(description)));}
    private void assertGone(String description){assertTrue("Still visible: "+description,device.wait(Until.gone(By.desc(description)),TIMEOUT));}
    private void assertCollapsed(String pane){assertVisible("Expand "+pane);assertGone("Collapse "+pane);assertTrue("A collapsed "+pane+" pane must be a narrow rail",width(pane.equals("posts")?"Posts pane":"Channels pane")<=60);}
    private void assertExpanded(String pane){assertVisible("Collapse "+pane);assertGone("Expand "+pane);assertTrue("An expanded "+pane+" pane must show its list",width(pane.equals("posts")?"Posts pane":"Channels pane")>150);}
    private int width(String description){device.waitForIdle();return find(By.desc(description)).getVisibleBounds().width();}
    private void clickDescription(String description){find(By.desc(description)).click();device.waitForIdle();}
    private void clickText(String text){UiObject2 target=device.wait(Until.findObject(By.text(text)),2000);for(int n=0;target==null&&n<16;n++){UiObject2 scroll=device.findObject(By.scrollable(true));if(scroll==null)break;boolean moved=scroll.scroll(Direction.DOWN,.65f);device.waitForIdle();target=device.findObject(By.text(text));if(!moved)break;}assertNotNull("Missing navigation target: "+text,target);target.click();device.waitForIdle();}
    private void assertSelected(String post,String channel){JsonObject ui=repository.state.getAsJsonObject("ui");assertEquals(post,ClientRepository.text(ui,"post"));assertEquals(channel,ClientRepository.text(ui,"channel"));find(By.text(SELECTED_TITLE));}
    private void assertWeights(){JsonObject ui=repository.state.getAsJsonObject("ui");assertEquals(.54f,ui.get("preview_weight").getAsFloat(),.0001f);assertEquals(.24f,ui.get("posts_weight").getAsFloat(),.0001f);assertEquals(.22f,ui.get("channels_weight").getAsFloat(),.0001f);}
    private void inject(int action,long down,int x,int y){MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0);event.setSource(InputDevice.SOURCE_TOUCHSCREEN);try{assertTrue(InstrumentationRegistry.getInstrumentation().getUiAutomation().injectInputEvent(event,true));}finally{event.recycle();}}
}

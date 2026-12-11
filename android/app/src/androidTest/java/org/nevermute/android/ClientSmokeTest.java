package org.nevermute.android;

import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.os.ParcelFileDescriptor;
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
import org.junit.runners.MethodSorters;
import org.nevermute.core.Protocol;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;
import static org.junit.Assert.*;

/** Smoke tests intentionally run only in an emulator, never against a user's phone state. */
@RunWith(AndroidJUnit4.class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class ClientSmokeTest {
    private static ClientRepository repository;
    private static UiDevice device;
    private static String channelId;
    private static String createdPostId;
    private static final long TIMEOUT=30000;
    private static final String NAME="Smoke publishing channel";
    private static final String TITLE="Signed smoke publication";

    @BeforeClass public static void emulatorFixture() throws Exception {
        Assume.assumeTrue("This fixture must not reset a physical phone",Build.HARDWARE.contains("ranchu")||Build.HARDWARE.contains("goldfish")||Build.MODEL.startsWith("sdk")||Build.FINGERPRINT.contains("generic"));
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        device=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        if(Build.VERSION.SDK_INT>=33){try(ParcelFileDescriptor ignored=InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand("pm grant "+context.getPackageName()+" android.permission.POST_NOTIFICATIONS")){}}
        repository=ClientRepository.open(context);
        // Test-only emulator fixture. Private phone data is protected by the assumption above.
        synchronized(repository){
            for(String key:new String[]{"networks","channels","posts","jobs","folders"})repository.state.add(key,new JsonArray());
            repository.state.add("ui",new JsonObject());repository.state.add("draft",new JsonObject());
            repository.folders().add("General");repository.addNetwork(Protocol.defaultNetwork());repository.save();
        }
    }

    @Test public void test01_firstLaunchWalkthroughIsLocalAndVerified() throws Exception {
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            click("Open local walkthrough");
            waitForText("Welcome to NeverMute").click();
            assertNotNull(device.wait(Until.findObject(By.textStartsWith("LOCAL EXAMPLE")),TIMEOUT));
            assertFalse("A local example must not claim network publication",device.hasObject(By.text("DHT pointer published")));
            JsonObject sample=null;for(JsonElement e:repository.channels())if(ClientRepository.bool(e.getAsJsonObject(),"sample"))sample=e.getAsJsonObject();
            assertNotNull(sample);assertFalse(ClientRepository.bool(sample,"owned"));
            JsonObject post=repository.channelPosts(ClientRepository.text(sample,"id")).get(0);
            assertEquals("Ready locally",ClientRepository.text(post,"status"));
            Protocol.verifyPackage(repository.packageDir(post),true);
        }
    }

    @Test public void test02_createChannelRecreateDraftAndPrepareSignedPost() throws Exception {
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            menu("Create Channel");
            field("Channel name").setText(NAME);field("Public channel description").setText("Generated only by the emulator UI smoke suite.");field("Channel password · at least 8 characters").setText("smoke-channel-password-2026");
            click("Create");
            assertNotNull(device.wait(Until.findObject(By.textStartsWith("#0")),TIMEOUT));
            for(JsonElement e:repository.channels())if(NAME.equals(ClientRepository.text(e.getAsJsonObject(),"name")))channelId=ClientRepository.text(e.getAsJsonObject(),"id");
            assertNotNull(channelId);assertTrue(ClientRepository.bool(repository.channel(channelId),"owned"));
            menu("Create Post");
            field("Title").setText(TITLE);field("Short summary · 200 characters").setText("Short smoke summary.");field("Long summary · 800 characters").setText("A signed local publication built through the Android editor.");field("Article · Markdown").setText("# Smoke article\n\nThis draft must survive activity recreation.");field("Previous-post links").setText("2");
            scenario.recreate();
            assertEquals(TITLE,field("Title").getText());
            assertTrue(field("Article · Markdown").getText().contains("survive activity recreation"));
            scrollToAndClick("Prepare signed post");
            assertNotNull(device.wait(Until.findObject(By.text(TITLE).clazz("android.widget.TextView")),TIMEOUT));
            assertNotNull(waitForText("← Posts"));
            assertTrue("The editor must close after preparing the publication",device.wait(Until.gone(matchingText("Prepare signed post")),TIMEOUT));
            assertTrue("Signing must finish before preview navigation",device.wait(Until.gone(By.textStartsWith("Preparing and signing publication")),TIMEOUT));
            JsonObject post=repository.channelPosts(channelId).get(0);createdPostId=ClientRepository.text(post,"id");
            assertEquals("1",ClientRepository.text(post,"index"));assertEquals("Ready locally",ClientRepository.text(post,"status"));
            Protocol.verifyPackage(repository.packageDir(post),true);
            assertFalse(device.hasObject(By.text("DHT pointer published")));
            StringBuilder longArticle=new StringBuilder("# Complete long article\n\n");for(int i=0;i<2000;i++)longArticle.append("This paragraph belongs to the complete article, beyond the bounded preview.\n");
            // A background publication arriving during a gesture must not cancel navigation.
            Rect back=waitForText("← Posts").getVisibleBounds();long downTime=SystemClock.uptimeMillis();
            injectTouch(MotionEvent.ACTION_DOWN,downTime,back.centerX(),back.centerY());JsonObject longPost;
            try{
                longPost=repository.preparePost(channelId,"Long article smoke","An article with an explicit excerpt.","The complete article is stored in content.",longArticle.toString(),2,Collections.emptyList(),Collections.emptyMap());
                SystemClock.sleep(1200); // Cross the repository observer interval while the pointer is held.
            }finally{injectTouch(MotionEvent.ACTION_UP,downTime,back.centerX(),back.centerY());}
            device.waitForIdle();click("Long article smoke");
            assertNotNull(device.wait(Until.findObject(By.textStartsWith("EXCERPT")),TIMEOUT));
            assertNotNull(device.findObject(matchingText("Save full article…")));
            JsonObject preview=Protocol.verifyPackage(repository.packageDir(longPost),true).getAsJsonObject("preview");
            assertEquals("excerpt",ClientRepository.text(preview.getAsJsonObject("article"),"representation"));
        }
    }

    @Test public void test03_folderAndCacheSettingsPersist() throws Exception {
        assertNotNull(channelId);
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            menu("New folder");field("Folder name · use / for nesting").setText("Smoke/Folder");click("Create");
            menu("Channel Settings");
            field("Folder").click();click("Smoke/Folder");
            field("Cache policy").click();click("Retain for D days");
            field("Local display name").setText("Smoke alias");field("N posts").setText("3");field("D days").setText("7");
            scrollToText("Automatically cache content").click();
            field("Per-post automatic cache limit · MiB").setText("8");field("Channel cache budget · MiB").setText("32");field("Total app cache · MiB").setText("64");
            click("Save");
            JsonObject channel=repository.channel(channelId);
            assertEquals("Smoke alias",ClientRepository.text(channel,"name"));assertEquals("Smoke/Folder",ClientRepository.text(channel,"folder"));
            assertEquals("days",ClientRepository.text(channel,"cache_mode"));assertEquals(7,ClientRepository.number(channel,"cache_days",0));assertTrue(ClientRepository.bool(channel,"cache_content"));
            assertEquals(8*1048576L,ClientRepository.number(channel,"post_limit_bytes",0));assertEquals(64*1048576L,ClientRepository.number(repository.state,"global_cache_limit_bytes",0));
            scenario.recreate();assertEquals("days",ClientRepository.text(repository.channel(channelId),"cache_mode"));
            menu("Select Channel");click("Local walkthrough · Following");click("Welcome to NeverMute");
            click("← Posts");click("Channels");waitForText("Smoke alias").longClick();click("Cancel");
            JsonObject ui=repository.state.getAsJsonObject("ui");assertEquals(channelId,ClientRepository.text(ui,"channel"));
            assertEquals("Long-press settings must select a post in the same channel",channelId,ClientRepository.text(repository.post(ClientRepository.text(ui,"post")),"channel_id"));
        }
    }

    @Test public void test04_keystoreBackupAndPackageRoundTrip() throws Exception {
        assertNotNull(channelId);assertNotNull(createdPostId);
        JsonObject channel=repository.channel(channelId),identity=repository.identity(channel);
        String backup=repository.exportBackup(channelId,"encrypted-backup-password");
        assertFalse("Backup must not expose the signing seed",backup.contains(ClientRepository.text(identity,"private_seed")));
        try{repository.restoreBackup(backup,"incorrect-password");fail("Wrong password must fail authentication");}catch(Exception expected){}
        JsonObject restored=repository.restoreBackup(backup,"encrypted-backup-password");
        assertEquals(channelId,ClientRepository.text(restored,"id"));assertEquals(ClientRepository.text(identity,"public_key"),ClientRepository.text(repository.identity(restored),"public_key"));
        File zip=repository.zipPost(repository.post(createdPostId));
        JsonObject imported;try(InputStream input=new FileInputStream(zip)){imported=repository.importZip(input);}
        assertEquals(createdPostId,ClientRepository.text(imported,"id"));Protocol.verifyPackage(repository.packageDir(imported),true);
        ByteArrayOutputStream attack=new ByteArrayOutputStream();try(ZipOutputStream out=new ZipOutputStream(attack)){out.putNextEntry(new ZipEntry("../outside.txt"));out.write("unsafe".getBytes(StandardCharsets.UTF_8));out.closeEntry();}
        try{repository.importZip(new ByteArrayInputStream(attack.toByteArray()));fail("Path traversal archive must be rejected");}catch(IOException expected){assertTrue(expected.getMessage().toLowerCase(Locale.ROOT).contains("path"));}
    }

    private static void menu(String item){click("☰");click(item);}
    private static void injectTouch(int action,long downTime,int x,int y){MotionEvent event=MotionEvent.obtain(downTime,SystemClock.uptimeMillis(),action,x,y,0);event.setSource(InputDevice.SOURCE_TOUCHSCREEN);try{assertTrue("Touch event must reach the app",InstrumentationRegistry.getInstrumentation().getUiAutomation().injectInputEvent(event,true));}finally{event.recycle();}}
    private static void click(String text){waitForText(text).click();device.waitForIdle();}
    private static BySelector matchingText(String text){return By.text(Pattern.compile(Pattern.quote(text),Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE));}
    private static UiObject2 waitForText(String text){UiObject2 object=device.wait(Until.findObject(matchingText(text)),TIMEOUT);assertNotNull("Missing UI element: "+text,object);return object;}
    private static UiObject2 field(String description){UiObject2 found=device.wait(Until.findObject(By.desc(description)),1000);for(int pass=0;found==null&&pass<2;pass++){for(int i=0;found==null&&i<12;i++){UiObject2 scroll=device.findObject(By.scrollable(true));if(scroll==null)break;boolean moved=scroll.scroll(pass==0?Direction.DOWN:Direction.UP,.55f);device.waitForIdle();found=device.findObject(By.desc(description));if(!moved)break;}}assertNotNull("Missing field: "+description,found);return found;}
    private static UiObject2 scrollToText(String text){UiObject2 found=device.findObject(matchingText(text));for(int i=0;found==null&&i<12;i++){UiObject2 scroll=device.findObject(By.scrollable(true));assertNotNull("No scrollable form",scroll);scroll.scroll(Direction.DOWN,.65f);device.waitForIdle();found=device.findObject(matchingText(text));}assertNotNull("Missing form item: "+text,found);return found;}
    private static void scrollToAndClick(String text){UiObject2 object=device.findObject(matchingText(text));if(object==null)object=scrollToText(text);object.click();}
}

package org.nevermute.android;

import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.*;
import com.google.gson.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.nevermute.core.PostLinks;
import org.nevermute.core.Protocol;
import java.nio.charset.StandardCharsets;
import java.io.InputStream;
import java.util.*;
import java.util.regex.Pattern;
import static org.junit.Assert.*;

/** Non-destructive, emulator-only share and upgrade checks. No fixture channels are removed or published. */
@RunWith(AndroidJUnit4.class)
public class LinkSharingTest {
    private static final String HASH=repeat('d',64);
    private static final long TIMEOUT=15000;
    private static ClientRepository repository;
    private static UiDevice device;

    @BeforeClass public static void readOnlyEmulatorFixture() throws Exception {
        Assume.assumeTrue("This suite is intended for the emulator",Build.HARDWARE.contains("ranchu")||Build.HARDWARE.contains("goldfish")||Build.MODEL.startsWith("sdk")||Build.FINGERPRINT.contains("generic"));
        repository=ClientRepository.open(InstrumentationRegistry.getInstrumentation().getTargetContext());
        device=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        if(Build.VERSION.SDK_INT>=33){try(InputStream result=new ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand("pm grant "+repository.context.getPackageName()+" android.permission.POST_NOTIFICATIONS"))){byte[] buffer=new byte[256];while(result.read(buffer)!=-1){}}}
    }

    @Test public void recordedV2HashOffersSelectableLinksAndExplicitCopy() throws Exception {
        JsonObject post=sample(true);int jobsBefore=repository.jobs().size();
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            scenario.onActivity(activity->activity.shareLink(post));
            assertEquals(PostLinks.neverMute(post),find(By.desc("NeverMute link")).getText());
            assertEquals(PostLinks.magnet(post),find(By.desc("Magnet link")).getText());
            click("Copy magnet");String[] clipboard={null};scenario.onActivity(activity->{ClipboardManager c=(ClipboardManager)activity.getSystemService(Context.CLIPBOARD_SERVICE);clipboard[0]=c.getPrimaryClip().getItemAt(0).coerceToText(activity).toString();});
            assertTrue(clipboard[0].startsWith("magnet:?xt=urn:btmh:1220"+HASH));assertEquals(PostLinks.magnet(post),clipboard[0]);
            click("Copy both");scenario.onActivity(activity->{ClipboardManager c=(ClipboardManager)activity.getSystemService(Context.CLIPBOARD_SERVICE);clipboard[0]=c.getPrimaryClip().getItemAt(0).coerceToText(activity).toString();});
            assertEquals(PostLinks.neverMute(post)+"\n"+PostLinks.magnet(post),clipboard[0]);
            assertNotNull(find(matchingText("Share both")));assertNotNull(find(matchingText("Share NeverMute")));assertNotNull(find(matchingText("Share magnet")));
            assertEquals("Sharing must not enqueue publication",jobsBefore,repository.jobs().size());click("Close");
        }
    }

    @Test public void unpublishedPostDoesNotInventMagnetHash() throws Exception {
        JsonObject post=sample(false);post.addProperty("status","Ready locally");
        // A stale display-only URI is not a recorded torrent hash.
        post.addProperty("magnet","magnet:?xt=urn:btmh:1220"+HASH);
        int jobsBefore=repository.jobs().size();
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            scenario.onActivity(activity->activity.shareLink(post));
            assertNotNull(find(By.textStartsWith("No torrent infohash is recorded")));
            assertNull(device.findObject(By.desc("Magnet link")));
            assertNull(device.findObject(matchingText("Copy magnet")));assertNull(device.findObject(matchingText("Share both")));
            click("Copy NeverMute");String[] text={null};scenario.onActivity(activity->{ClipboardManager c=(ClipboardManager)activity.getSystemService(Context.CLIPBOARD_SERVICE);text[0]=c.getPrimaryClip().getItemAt(0).coerceToText(activity).toString();});
            assertEquals(PostLinks.neverMute(post),text[0]);assertEquals(jobsBefore,repository.jobs().size());click("Close");
        }
    }

    @Test public void manifestResolvesBothSchemesAndRejectsV1Once() throws Exception {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        for(String link:new String[]{PostLinks.neverMute(sample(true)),PostLinks.magnet(sample(true))}){
            Intent implicit=new Intent(Intent.ACTION_VIEW,Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE);
            boolean found=false;for(ResolveInfo result:context.getPackageManager().queryIntentActivities(implicit,PackageManager.MATCH_DEFAULT_ONLY))if(context.getPackageName().equals(result.activityInfo.packageName))found=true;
            assertTrue("Installed client must handle "+Uri.parse(link).getScheme(),found);
        }
        int jobsBefore=repository.jobs().size();Intent unsupported=new Intent(context,MainActivity.class).setAction(Intent.ACTION_VIEW).setData(Uri.parse("magnet:?xt=urn:btih:"+repeat('d',40)));
        BySelector error=By.text(Pattern.compile("(?is).*BitTorrent v1 magnets are unsupported.*"));
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(unsupported)){
            assertNotNull(find(error));
            scenario.recreate();assertTrue("Recreation must not reopen the consumed URL",device.wait(Until.gone(error),3000));
            assertEquals("Unsupported v1 URL must fail before a network job is queued",jobsBefore,repository.jobs().size());
        }
    }

    @Test public void existingOwnedIdentityRemainsUsableWithoutMutatingItsIndex() throws Exception {
        JsonObject owned=null;for(JsonElement entry:repository.channels())if(ClientRepository.bool(entry.getAsJsonObject(),"owned")){owned=entry.getAsJsonObject();break;}
        Assume.assumeNotNull(owned);
        String id=ClientRepository.text(owned,"id");long index=ClientRepository.number(owned,"last_index",-1);
        JsonObject identity=repository.identity(owned);byte[] challenge="NeverMute/upgrade-check/v2".getBytes(StandardCharsets.UTF_8);
        byte[] signature=Protocol.sign(Protocol.unhex(ClientRepository.text(identity,"private_seed")),challenge);
        assertTrue(Protocol.verify(Protocol.unhex(ClientRepository.text(identity,"public_key")),challenge,signature));
        assertEquals(ClientRepository.text(owned,"root_search_key"),Protocol.searchKey(identity,0));
        assertEquals(40,Protocol.searchKey(identity,index+1).length());
        assertEquals("Read-only upgrade check must not reserve a post index",index,ClientRepository.number(repository.channel(id),"last_index",-1));
    }

    @Test public void cachedLogicalLinkOpensWithoutAnotherDiscoveryJob() throws Exception {
        JsonObject cached=null;for(JsonElement entry:repository.posts()){
            JsonObject candidate=entry.getAsJsonObject();try{Protocol.verifyPackage(repository.packageDir(candidate),false);cached=candidate.deepCopy();break;}catch(Exception ignored){}
        }
        Assume.assumeNotNull(cached);final JsonObject selected=cached;
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();int jobsBefore=repository.jobs().size();
        Intent link=new Intent(context,MainActivity.class).setAction(Intent.ACTION_VIEW).setData(Uri.parse(PostLinks.neverMute(selected)));
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(link)){
            assertNotNull(find(By.text(ClientRepository.text(selected,"title"))));
            assertEquals(ClientRepository.text(selected,"id"),ClientRepository.text(repository.state.getAsJsonObject("ui"),"post"));
            scenario.recreate();assertNotNull(find(By.text(ClientRepository.text(selected,"title"))));
            assertEquals("Recreation must not repeat cached-link discovery",jobsBefore,repository.jobs().size());
        }
    }

    private static JsonObject sample(boolean hash){JsonObject p=new JsonObject();p.addProperty("network_id",repeat('a',64));p.addProperty("author_id",repeat('b',64));p.addProperty("search_key",repeat('c',40));p.addProperty("title","Link sharing fixture & Unicode Ω");if(hash)p.addProperty("infohash",HASH);return p;}
    private static String repeat(char value,int count){char[]chars=new char[count];Arrays.fill(chars,value);return new String(chars);}
    private static BySelector matchingText(String text){return By.text(Pattern.compile(Pattern.quote(text),Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE));}
    private static UiObject2 find(BySelector selector){UiObject2 value=device.wait(Until.findObject(selector),TIMEOUT);if(value==null){for(int pass=0;value==null&&pass<2;pass++)for(int n=0;n<10&&value==null;n++){UiObject2 scroll=device.findObject(By.scrollable(true));if(scroll==null)break;boolean moved=scroll.scroll(pass==0?Direction.DOWN:Direction.UP,.55f);device.waitForIdle();value=device.findObject(selector);if(!moved)break;}}assertNotNull("Missing UI element: "+selector,value);return value;}
    private static void click(String text){find(matchingText(text)).click();device.waitForIdle();}
}

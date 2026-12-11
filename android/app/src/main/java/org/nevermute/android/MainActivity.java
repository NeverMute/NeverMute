package org.nevermute.android;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.text.*;
import android.text.method.LinkMovementMethod;
import android.view.*;
import android.widget.*;
import com.google.gson.*;
import org.nevermute.core.Protocol;
import org.nevermute.core.PostLinks;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.function.Consumer;

/** Native, window-size-adaptive phone and DeX interface. */
public final class MainActivity extends Activity {
    private static final int BG=0xff0b1220, PANEL=0xff111d30, CARD=0xff19283e, LINE=0xff2a3c55;
    private static final int WHITE=0xffedf5ff, MUTED=0xff91a8c1, ACCENT=0xff59e1c1, AMBER=0xffffce82;
    private static final int PICK_FILES=21,PICK_IMAGE=22,IMPORT_PACKAGE=23,EXPORT_FILE=24,IMPORT_BACKUP=25;
    private ClientRepository repo;
    private NetworkController network;
    private LinearLayout screen,body;
    private View previewPanel,postsPanel,channelsPanel;
    private boolean multiPanePosts,multiPaneChannels,postsCollapsed,channelsCollapsed;
    private float[] expandedPaneWeights;
    private final Map<String,ScrollView> visiblePaneScrolls=new HashMap<>();
    private String channelId="",postId="",page="channels";
    private Dialog editor;
    private boolean loadingDraft;
    private boolean touchActive;
    private long observedRevision;
    private final List<Dialog> progressWindows=new ArrayList<>();
    private TextView transferStatus;
    private TextView swarmStatusView;
    private String swarmStatusPostId="";
    private JsonObject lastSwarmSample;
    private boolean resumed;
    private long swarmGeneration;
    private String latestStatus="ANDROID PREVIEW  •  Signed packages  •  Phone + DeX";
    private String consumedLaunchLink="";
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Runnable persistDraft=()->{try{repo.save();}catch(Exception ignored){}};
    private final Runnable pollSwarmStatus=this::sampleSwarmStatus;
    private final Runnable observeState=new Runnable(){public void run(){if(repo!=null&&!isDestroyed()&&!isFinishing()){if(!touchActive&&repo.revision()!=observedRevision){if(editor!=null&&editor.isShowing()&&!ClientRepository.bool(repo.state.getAsJsonObject("draft"),"active"))editor.dismiss();if(editor==null||!editor.isShowing()){JsonObject ui=repo.state.getAsJsonObject("ui");channelId=ClientRepository.value(ui,"channel",channelId);postId=ClientRepository.value(ui,"post",postId);page=ClientRepository.value(ui,"page",page);render();}}handler.postDelayed(this,1000);}}};

    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        if(saved!=null)consumedLaunchLink=saved.getString("consumedLaunchLink","");
        getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
        try{
            repo=ClientRepository.open(this);network=new NetworkController(this,repo);
            if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},42);
            JsonObject ui=repo.state.getAsJsonObject("ui");
            channelId=ClientRepository.text(ui,"channel");postId=ClientRepository.text(ui,"post");page=ClientRepository.value(ui,"page","channels");
            render();
            if(ClientRepository.bool(repo.state.getAsJsonObject("draft"),"active"))handler.postDelayed(()->showEditor(false),300);
            handleLaunchLink(getIntent());
        }catch(Exception e){TextView error=text("Cannot open NeverMute\n\n"+message(e),18,WHITE);error.setPadding(dp(24),dp(60),dp(24),dp(24));error.setBackgroundColor(BG);setContentView(error);}
    }
    @Override public void onConfigurationChanged(Configuration c){super.onConfigurationChanged(c);if(repo!=null){saveSelection();render();}}
    @Override protected void onSaveInstanceState(Bundle out){saveSelection();out.putString("consumedLaunchLink",consumedLaunchLink);super.onSaveInstanceState(out);}
    @Override protected void onResume(){super.onResume();resumed=true;handler.removeCallbacks(observeState);handler.post(observeState);scheduleSwarmStatus();}
    @Override protected void onPause(){resumed=false;invalidateSwarmStatus(false);handler.removeCallbacks(observeState);saveSelection();super.onPause();}
    @Override protected void onDestroy(){invalidateSwarmStatus(true);handler.removeCallbacks(observeState);handler.removeCallbacks(persistDraft);if(editor!=null&&editor.isShowing())dismissSafely(editor);for(Dialog dialog:new ArrayList<>(progressWindows))dismissSafely(dialog);progressWindows.clear();super.onDestroy();}
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);consumedLaunchLink="";handleLaunchLink(intent);}
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        int action=event.getActionMasked();if(action==MotionEvent.ACTION_DOWN)touchActive=true;
        // A repository refresh must not detach the pressed view before it receives ACTION_UP.
        try{return super.dispatchTouchEvent(event);}finally{if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)touchActive=false;}
    }
    @Override public void onBackPressed(){if(editor!=null&&editor.isShowing()){editor.dismiss();return;}if("preview".equals(page)){showPosts();}else if("posts".equals(page)){showChannels();}else super.onBackPressed();}
    @Override public boolean onKeyDown(int code,KeyEvent e){if(e.isCtrlPressed()&&code==KeyEvent.KEYCODE_N){if(owned())showEditor(true);return true;}if(e.isCtrlPressed()&&code==KeyEvent.KEYCODE_R){refresh();return true;}if(code==KeyEvent.KEYCODE_ESCAPE){onBackPressed();return true;}return super.onKeyDown(code,e);}

    private void render(){
        if(repo==null)return;
        invalidateSwarmStatus(true);
        previewPanel=postsPanel=channelsPanel=null;multiPanePosts=multiPaneChannels=false;expandedPaneWeights=null;visiblePaneScrolls.clear();
        screen=vertical();screen.setBackgroundColor(BG);screen.setPadding(dp(12),0,dp(12),dp(8));
        if(Build.VERSION.SDK_INT>=30){getWindow().setDecorFitsSystemWindows(false);screen.setOnApplyWindowInsetsListener((v,insets)->{android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.captionBar());v.setPadding(dp(12)+bars.left,bars.top,dp(12)+bars.right,dp(8)+bars.bottom);return insets;});}
        LinearLayout header=horizontal();header.setGravity(Gravity.CENTER_VERTICAL);header.setPadding(dp(2),dp(10),dp(2),dp(10));
        Button menu=button("☰",this::showMenu);menu.setTextSize(23);header.addView(menu,new LinearLayout.LayoutParams(dp(46),dp(44)));
        LinearLayout brand=vertical();TextView logo=text("NeverMute",24,WHITE);logo.setTypeface(Typeface.DEFAULT,Typeface.BOLD);brand.addView(logo);
        brand.addView(text("YOUR SOURCES. YOUR CHOICE.",10,ACCENT));header.addView(brand,new LinearLayout.LayoutParams(0,-2,1));
        if(owned())header.addView(button("＋ Post",()->showEditor(true)));
        else if(!channelId.isEmpty())header.addView(button("↻",this::refresh));
        screen.addView(header);
        body=horizontal();body.setGravity(Gravity.TOP);screen.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        int width=getResources().getConfiguration().screenWidthDp;
        if(width>=1000)buildMultiPane(true);
        else if(width>=680&& !"channels".equals(page))buildMultiPane(false);
        else body.addView("preview".equals(page)?previewPane():"posts".equals(page)?postsPane():channelsPane(),new LinearLayout.LayoutParams(-1,-1));
        transferStatus=text(latestStatus,10,MUTED);transferStatus.setPadding(dp(4),dp(7),0,0);screen.addView(transferStatus);
        setContentView(screen);screen.requestApplyInsets();saveSelection();observedRevision=repo.revision();resizeEditor();scheduleSwarmStatus();
    }

    private void buildMultiPane(boolean wide){
        multiPanePosts=true;multiPaneChannels=wide;JsonObject ui=repo.state.getAsJsonObject("ui");
        postsCollapsed=ClientRepository.bool(ui,"posts_collapsed");channelsCollapsed=wide&&ClientRepository.bool(ui,"channels_collapsed");
        expandedPaneWeights=wide?new float[]{paneWeight(ui,"preview_weight",.54f),paneWeight(ui,"posts_weight",.24f),paneWeight(ui,"channels_weight",.22f)}:new float[]{paneWeight(ui,"medium_preview_weight",.64f),paneWeight(ui,"medium_posts_weight",.36f)};
        float total=0;for(float weight:expandedPaneWeights)total+=weight;for(int i=0;i<expandedPaneWeights.length;i++)expandedPaneWeights[i]/=total;
        previewPanel=previewPane();postsPanel=postsCollapsed?collapsedPane("posts"):postsPane();
        body.addView(previewPanel,new LinearLayout.LayoutParams(0,-1,1));body.addView(dragDivider(previewPanel,postsPanel,0,1));body.addView(postsPanel,new LinearLayout.LayoutParams(dp(postsCollapsed?48:160),-1));
        if(wide){channelsPanel=channelsCollapsed?collapsedPane("channels"):channelsPane();body.addView(dragDivider(postsPanel,channelsPanel,1,2));body.addView(channelsPanel,new LinearLayout.LayoutParams(dp(channelsCollapsed?48:160),-1));}
        final LinearLayout paneBody=body;
        paneBody.addOnLayoutChangeListener((v,l,t,r,b,oldL,oldT,oldR,oldB)->{if(r-l!=oldR-oldL)applyPaneWidths(paneBody);});
        paneBody.post(()->applyPaneWidths(paneBody));
    }
    private float paneWeight(JsonObject ui,String key,float fallback){try{float value=ui.get(key).getAsFloat();return Float.isFinite(value)&&value>0?Math.max(.05f,Math.min(.9f,value)):fallback;}catch(RuntimeException invalid){return fallback;}}
    private int paneContentWidth(){return Math.max(1,body.getWidth()-dp(multiPaneChannels?20:10));}
    private void applyPaneWidths(LinearLayout paneBody){
        if(body!=paneBody||!multiPanePosts||expandedPaneWeights==null||body.getWidth()==0)return;
        int available=paneContentWidth(),minimum=Math.min(dp(160),Math.max(dp(48),available/4));
        int posts=postsCollapsed?dp(48):Math.max(minimum,Math.round(available*expandedPaneWeights[1]));
        int channels=!multiPaneChannels?0:channelsCollapsed?dp(48):Math.max(minimum,Math.round(available*expandedPaneWeights[2]));
        int excess=posts+channels-Math.max(0,available-Math.min(dp(260),available/2));
        int postSpare=postsCollapsed?0:Math.max(0,posts-minimum),channelSpare=!multiPaneChannels||channelsCollapsed?0:Math.max(0,channels-minimum),spare=postSpare+channelSpare;
        if(excess>0&&spare>0){int reduction=Math.min(excess,spare),fromPosts=Math.round(reduction*(postSpare/(float)spare));posts-=fromPosts;channels-=reduction-fromPosts;}
        setPaneWidth(postsPanel,posts);if(multiPaneChannels)setPaneWidth(channelsPanel,channels);
    }
    private void setPaneWidth(View pane,int width){LinearLayout.LayoutParams lp=(LinearLayout.LayoutParams)pane.getLayoutParams();if(lp.width!=width||lp.weight!=0){lp.width=width;lp.weight=0;pane.setLayoutParams(lp);}}
    private void savePaneWeights(){
        if(expandedPaneWeights==null)return;JsonObject ui=repo.state.getAsJsonObject("ui");
        if(multiPaneChannels){ui.addProperty("preview_weight",expandedPaneWeights[0]);ui.addProperty("posts_weight",expandedPaneWeights[1]);ui.addProperty("channels_weight",expandedPaneWeights[2]);}
        else {ui.addProperty("medium_preview_weight",expandedPaneWeights[0]);ui.addProperty("medium_posts_weight",expandedPaneWeights[1]);}persist();
    }
    private void togglePane(String key){JsonObject ui=repo.state.getAsJsonObject("ui");ui.addProperty(key+"_collapsed",!ClientRepository.bool(ui,key+"_collapsed"));persist();render();}
    private void showPosts(){if(multiPanePosts)repo.state.getAsJsonObject("ui").addProperty("posts_collapsed",false);page="posts";render();}
    private void showChannels(){if(multiPaneChannels)repo.state.getAsJsonObject("ui").addProperty("channels_collapsed",false);page="channels";render();}
    private View collapsedPane(String key){
        FrameLayout rail=new FrameLayout(this);rail.setBackground(shape(PANEL,14));rail.setContentDescription("posts".equals(key)?"Posts pane":"Channels pane");rail.setTag("pane."+key);
        FrameLayout.LayoutParams expand=new FrameLayout.LayoutParams(dp(48),dp(48),Gravity.TOP|Gravity.END);expand.topMargin=dp(12);rail.addView(paneToggle(key,true),expand);
        TextView label=text("posts".equals(key)?"Posts":"Channels",12,MUTED);label.setGravity(Gravity.CENTER);label.setRotation(90);label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams title=new FrameLayout.LayoutParams(dp(112),dp(48),Gravity.TOP|Gravity.CENTER_HORIZONTAL);title.topMargin=dp(92);rail.addView(label,title);return rail;
    }
    private Button paneToggle(String key,boolean collapsed){Button toggle=button(collapsed?"+":"−",()->togglePane(key));toggle.setTextSize(24);toggle.setMinWidth(0);toggle.setMinimumWidth(0);toggle.setMinHeight(dp(48));toggle.setMinimumHeight(dp(48));toggle.setPadding(0,0,0,0);toggle.setContentDescription((collapsed?"Expand ":"Collapse ")+key);return toggle;}
    private View paneHeading(String title,String subtitle,String key,boolean collapsible){
        if(!collapsible)return sectionTitle(title,subtitle);LinearLayout heading=horizontal();heading.setGravity(Gravity.TOP);
        View label=sectionTitle(title,subtitle);heading.addView(label,new LinearLayout.LayoutParams(0,-2,1));heading.addView(paneToggle(key,false),new LinearLayout.LayoutParams(dp(48),dp(48)));return heading;
    }

    private void invalidateSwarmStatus(boolean detach){
        handler.removeCallbacks(pollSwarmStatus);swarmGeneration++;lastSwarmSample=null;
        if(swarmStatusView!=null){swarmStatusView.setText(SwarmStatusFormatter.format(null,System.currentTimeMillis()).text());swarmStatusView.setTextColor(MUTED);}
        if(detach){swarmStatusView=null;swarmStatusPostId="";}
    }
    private void scheduleSwarmStatus(){
        handler.removeCallbacks(pollSwarmStatus);
        if(resumed&&network!=null&&swarmStatusView!=null&&!swarmStatusPostId.isEmpty())handler.post(pollSwarmStatus);
    }
    private void sampleSwarmStatus(){
        if(!resumed||isDestroyed()||isFinishing()||network==null||swarmStatusView==null||!postId.equals(swarmStatusPostId))return;
        final String selectedId=swarmStatusPostId;final TextView target=swarmStatusView;final long generation=++swarmGeneration;
        updateSwarmText(target,lastSwarmSample);handler.postDelayed(pollSwarmStatus,5000);
        network.swarmStatus(selectedId,snapshot->{
            if(!resumed||isDestroyed()||isFinishing()||generation!=swarmGeneration||target!=swarmStatusView||!selectedId.equals(postId)||!selectedId.equals(swarmStatusPostId))return;
            lastSwarmSample=selectedId.equals(ClientRepository.text(snapshot,"post_id"))?snapshot.deepCopy():null;
            updateSwarmText(target,lastSwarmSample);
        });
    }
    private void updateSwarmText(TextView target,JsonObject snapshot){
        SwarmStatusFormatter.Presentation status=SwarmStatusFormatter.format(snapshot,System.currentTimeMillis());String value=status.text();
        if(!value.contentEquals(target.getText()))target.setText(value);target.setTextColor(status.available?ACCENT:MUTED);
    }

    private View channelsPane(){
        LinearLayout column=pane();column.setTag("pane.channels");column.setContentDescription("Channels pane");column.addView(paneHeading("Channels",repo.channels().size()+" on this device","channels",multiPaneChannels));
        LinearLayout actions=horizontal();actions.addView(button("＋ Own",this::createChannel),new LinearLayout.LayoutParams(0,dp(42),1));actions.addView(button("＋ Follow",this::addChannel),new LinearLayout.LayoutParams(0,dp(42),1));column.addView(actions);
        ScrollView scroll=persistentScroll("channels");LinearLayout items=vertical();scroll.addView(items);column.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        if(repo.channels().isEmpty()){
            TextView welcome=text("Build a feed you control",23,WHITE);welcome.setPadding(dp(12),dp(34),dp(12),dp(10));items.addView(welcome);
            TextView blurb=text("Create your own channel, import a signed package, or open a local walkthrough to explore the interface.",15,MUTED);blurb.setPadding(dp(12),0,dp(12),dp(20));items.addView(blurb);
            items.addView(button("Open local walkthrough",()->async("Preparing signed example",()->{repo.createLocalSample();return null;},v->{selectLastChannel();render();})));
            items.addView(button("Import publication package",()->pickPackage()));
        }
        LinkedHashSet<String> folders=new LinkedHashSet<>();for(JsonElement f:repo.folders())folders.add(f.getAsString());
        for(JsonElement c:repo.channels())folders.add(ClientRepository.value(c.getAsJsonObject(),"folder","General"));
        for(String folder:folders){
            TextView label=text("▾  "+folder,12,ACCENT);label.setTypeface(Typeface.DEFAULT,Typeface.BOLD);label.setPadding(dp(8),dp(22),0,dp(7));items.addView(label);
            for(JsonElement e:repo.channels()){
                JsonObject c=e.getAsJsonObject();if(!folder.equals(ClientRepository.value(c,"folder","General")))continue;
                LinearLayout card=vertical();card.setPadding(dp(12),dp(11),dp(10),dp(11));card.setBackground(shape(ClientRepository.text(c,"id").equals(channelId)?0xff244249:CARD,10));
                card.addView(text(ClientRepository.value(c,"name","Unnamed channel"),16,WHITE));
                card.addView(text(ClientRepository.bool(c,"sample")?"LOCAL WALKTHROUGH":ClientRepository.bool(c,"owned")?"MY CHANNEL":"FOLLOWING",10,ClientRepository.bool(c,"owned")?ACCENT:MUTED));
                card.setOnClickListener(v->selectChannel(ClientRepository.text(c,"id")));
                card.setOnLongClickListener(v->{selectChannel(ClientRepository.text(c,"id"));channelSettings();return true;});
                LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,-2);cp.setMargins(0,0,0,dp(7));items.addView(card,cp);
            }
        }
        column.addView(button("New folder",this::createFolder));return column;
    }

    private View postsPane(){
        LinearLayout column=pane();column.setTag("pane.posts");column.setContentDescription("Posts pane");JsonObject c=repo.channel(channelId);
        column.addView(paneHeading(c==null?"Posts":ClientRepository.value(c,"name","Channel"),c!=null&&ClientRepository.bool(c,"owned")?"Your signed publications":"Known publications","posts",multiPanePosts));
        LinearLayout nav=horizontal();nav.addView(button("Channels",this::showChannels),new LinearLayout.LayoutParams(0,dp(40),1));nav.addView(button("Refresh",this::refresh),new LinearLayout.LayoutParams(0,dp(40),1));column.addView(nav);
        if(c==null){column.addView(empty("Select a channel","Your posts will appear here."));return column;}
        ScrollView scroll=persistentScroll("posts");LinearLayout list=vertical();scroll.addView(list);column.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        List<JsonObject> posts=repo.channelPosts(channelId);
        if(posts.isEmpty())list.addView(empty("No known posts yet","Refresh the channel or import a publication. Discovery may take time."));
        for(JsonObject p:posts){
            LinearLayout card=vertical();card.setPadding(dp(12),dp(12),dp(12),dp(12));card.setBackground(shape(ClientRepository.text(p,"id").equals(postId)?0xff244249:CARD,10));
            card.addView(text("#"+ClientRepository.text(p,"index")+"   "+ClientRepository.value(p,"status","Known"),10,ACCENT));
            TextView title=text(ClientRepository.value(p,"title","Untitled"),17,WHITE);title.setTypeface(Typeface.DEFAULT,Typeface.BOLD);title.setPadding(0,dp(5),0,dp(5));card.addView(title);
            String summary=ClientRepository.text(p,"short_preview");if(!summary.isEmpty())card.addView(text(summary,12,MUTED));
            card.setOnClickListener(v->{postId=ClientRepository.text(p,"id");page="preview";p.addProperty("read",true);repo.state.getAsJsonObject("ui").addProperty("scroll_preview",0);render();});
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.setMargins(0,dp(8),0,0);list.addView(card,lp);
        }
        if(owned())column.addView(button("Create post",()->showEditor(true)));return column;
    }

    private View previewPane(){
        LinearLayout column=pane();column.setTag("pane.preview");column.setContentDescription("Preview pane");JsonObject p=repo.post(postId);
        column.addView(sectionTitle("Preview",p==null?"Read without an aggregator":ClientRepository.value(p,"status","")));
        if(p==null){column.addView(empty("A direct connection to the author","Select a post to read its preview and article. Files are downloaded only when you choose."));return column;}
        swarmStatusPostId=ClientRepository.text(p,"id");swarmStatusView=text(SwarmStatusFormatter.format(null,System.currentTimeMillis()).text(),12,MUTED);swarmStatusView.setContentDescription("Seeder status");swarmStatusView.setLines(3);swarmStatusView.setPadding(dp(6),0,dp(6),dp(8));column.addView(swarmStatusView);
        LinearLayout toolbar=horizontal();toolbar.addView(button("← Posts",this::showPosts));toolbar.addView(button("Export",()->exportPost(p)));toolbar.addView(button("Share link",()->shareLink(p)));column.addView(toolbar);
        ScrollView scroll=persistentScroll("preview");LinearLayout article=vertical();article.setPadding(dp(10),dp(12),dp(10),dp(20));scroll.addView(article);column.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        if(ClientRepository.bool(p,"sample")){TextView sample=text("LOCAL EXAMPLE · not announced to the network",12,AMBER);sample.setPadding(0,0,0,dp(12));article.addView(sample);}
        TextView title=text(ClientRepository.value(p,"title","Untitled"),30,WHITE);title.setTypeface(Typeface.DEFAULT,Typeface.BOLD);title.setTextIsSelectable(true);article.addView(title);
        TextView meta=text("POST "+ClientRepository.text(p,"index")+"  ·  "+ClientRepository.value(repo.channel(ClientRepository.text(p,"channel_id")),"name","Channel"),11,ACCENT);meta.setPadding(0,dp(9),0,dp(16));article.addView(meta);
        File dir=repo.packageDir(p);
        if(!new File(dir,"config/post.json").isFile()){
            article.addView(text("This publication is known, but its preview is not cached on this device.",15,MUTED));
            article.addView(button("Load preview",()->network.downloadPost(ClientRepository.text(p,"id"),false,this::networkProgress,this::networkError)));return column;
        }
        JsonObject verifiedMetadata;
        try{verifiedMetadata=Protocol.verifyPackage(dir,false);}catch(Exception e){article.addView(text("Preview verification failed: "+message(e),14,AMBER));article.addView(button("Reload verified preview",()->network.downloadPost(ClientRepository.text(p,"id"),false,this::networkProgress,this::networkError)));return column;}
        File preview=new File(dir,"preview");File[] images=preview.listFiles(f->f.getName().startsWith("large.")||f.getName().startsWith("medium."));
        if(images!=null&&images.length>0){Bitmap bmp=BitmapFactory.decodeFile(images[0].getAbsolutePath());if(bmp!=null){ImageView image=new ImageView(this);image.setImageBitmap(bmp);image.setAdjustViewBounds(true);image.setMaxHeight(dp(360));image.setScaleType(ImageView.ScaleType.FIT_CENTER);article.addView(image,new LinearLayout.LayoutParams(-1,-2));}}
        String summary=ClientRepository.text(p,"long_preview");if(!summary.isEmpty()){TextView t=text(summary,17,MUTED);t.setPadding(0,dp(16),0,dp(16));t.setTextIsSelectable(true);article.addView(t);}
        JsonObject articleInfo=verifiedMetadata.getAsJsonObject("preview").getAsJsonObject("article");
        if("excerpt".equals(ClientRepository.text(articleInfo,"representation"))){
            TextView excerpt=text("EXCERPT · The complete article is available in content.",12,AMBER);excerpt.setPadding(0,dp(8),0,dp(10));article.addView(excerpt);
            JsonObject fullText=articleInfo.getAsJsonObject("full_text");String fullPath=ClientRepository.text(fullText,"path");File complete=new File(dir,fullPath);
            if(complete.isFile())article.addView(button("Save full article…",()->async("Checking complete article",()->{if(complete.length()!=ClientRepository.number(fullText,"size",-1)||!Protocol.sha256File(complete).equals(ClientRepository.text(fullText,"sha256")))throw new IOException("The full article does not match its signed descriptor.");return complete;},file->exportFile(file,"text/markdown",file.getName()))));
            else article.addView(button("Download full article",()->network.downloadFile(ClientRepository.text(p,"id"),fullPath,this::networkProgress,this::networkError)));
        }
        article.addView(markdown(ClientRepository.value(p,"markdown",ClientRepository.text(p,"text"))));
        TextView filesTitle=text("Content",21,WHITE);filesTitle.setTypeface(Typeface.DEFAULT,Typeface.BOLD);filesTitle.setPadding(0,dp(28),0,dp(9));article.addView(filesTitle);
        File index=new File(dir,"content/index.json");
        if(index.exists()){
            try{JsonArray files=Protocol.verifyContentIndex(dir,verifiedMetadata.getAsJsonObject("content_index")).getAsJsonArray("files");
                if(files.isEmpty())article.addView(text("No attached content files.",14,MUTED));
                for(JsonElement e:files){JsonObject f=e.getAsJsonObject();String path=ClientRepository.text(f,"path");File local=new File(dir,path);
                    LinearLayout row=vertical();row.setPadding(dp(10),dp(10),dp(10),dp(10));row.setBackground(shape(CARD,8));
                    row.addView(text(path,14,WHITE));row.addView(text(formatBytes(ClientRepository.number(f,"size",0))+(local.exists()?" · Available locally":" · Not downloaded"),11,MUTED));
                    if(local.isFile())row.addView(button("Save file…",()->async("Checking file hash",()->{if(local.length()!=ClientRepository.number(f,"size",-1)||!Protocol.sha256File(local).equals(ClientRepository.text(f,"sha256")))throw new IOException("The local file does not match its signed catalogue entry.");return local;},verifiedFile->exportFile(verifiedFile,"application/octet-stream",verifiedFile.getName()))));
                    else row.addView(button("Download file",()->network.downloadFile(ClientRepository.text(p,"id"),path,this::networkProgress,this::networkError)));
                    LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.setMargins(0,0,0,dp(8));article.addView(row,lp);
                }
            }catch(Exception e){article.addView(text("Catalogue unavailable: "+message(e),13,AMBER));}
        }else {article.addView(text("The content catalogue has not been downloaded.",14,MUTED));article.addView(button("Load file list",()->network.fetchContentIndex(ClientRepository.text(p,"id"),this::networkProgress,this::networkError)));}
        article.addView(button("Download content",()->network.downloadPost(ClientRepository.text(p,"id"),true,this::networkProgress,this::networkError)));
        if(ClientRepository.bool(repo.channel(ClientRepository.text(p,"channel_id")),"owned"))article.addView(button("Publish / retry this package",()->network.publish(p,this::networkProgress,this::networkError)));
        article.addView(button("Verify available metadata",()->async("Verifying signed metadata",()->{JsonObject verified=Protocol.verifyPackage(dir,false);if(index.exists())Protocol.verifyContentIndex(dir,verified.getAsJsonObject("content_index"));return verified;},r->{toast("Metadata verification passed");render();})));
        TextView identity=text("Network  "+shortId(ClientRepository.text(p,"network_id"))+"\nAuthor     "+shortId(ClientRepository.text(p,"author_id"))+"\nSearch     "+ClientRepository.text(p,"search_key"),10,MUTED);identity.setTypeface(Typeface.MONOSPACE);identity.setTextIsSelectable(true);identity.setPadding(0,dp(24),0,0);article.addView(identity);
        return column;
    }

    private void showMenu(){
        List<String> labels=new ArrayList<>(Arrays.asList("Select Channel","Add Channel","Create Network","Create Channel"));
        if(owned())labels.add("Create Post");labels.addAll(Arrays.asList("Channel Settings","Downloads","Backup / Restore","New folder","Import package","About"));
        new AlertDialog.Builder(this).setTitle("NeverMute").setItems(labels.toArray(new String[0]),(d,i)->{
            switch(labels.get(i)){
                case"Select Channel":selectChannelDialog();break;case"Add Channel":addChannel();break;case"Create Network":createNetwork();break;
                case"Create Channel":createChannel();break;case"Create Post":showEditor(true);break;case"Channel Settings":channelSettings();break;
                case"Downloads":downloads();break;case"Backup / Restore":backups();break;case"New folder":createFolder();break;case"Import package":pickPackage();break;
                default:new AlertDialog.Builder(this).setTitle("NeverMute · Android preview").setMessage("A native, adaptive client for phone and Samsung DeX.\n\nLocal packages use Ed25519 signatures and a bounded preview. Online actions show their actual transfer state; a local example is never labelled as a network publication.\n\nSource: github.com/NeverMute/NeverMute").setPositiveButton("Close",null).show();
            }
        }).show();
    }
    private void selectChannelDialog(){
        if(repo.channels().isEmpty()){toast("Create or add a channel first.");return;}String[]names=new String[repo.channels().size()];
        for(int i=0;i<names.length;i++){JsonObject c=repo.channels().get(i).getAsJsonObject();names[i]=ClientRepository.value(c,"name","Channel")+(ClientRepository.bool(c,"owned")?" · My channel":" · Following");}
        new AlertDialog.Builder(this).setTitle("Select Channel").setItems(names,(d,i)->selectChannel(ClientRepository.text(repo.channels().get(i).getAsJsonObject(),"id"))).show();
    }
    private void selectChannel(String id){channelId=id;List<JsonObject>p=repo.channelPosts(id);postId=p.isEmpty()?"":ClientRepository.text(p.get(0),"id");page="posts";render();}
    private void selectLastChannel(){if(!repo.channels().isEmpty())selectChannel(ClientRepository.text(repo.channels().get(repo.channels().size()-1).getAsJsonObject(),"id"));}
    private void addChannel(){EditText link=input("NeverMute address, BitTorrent v2 magnet, or N.A.SearchKey",false,4);new AlertDialog.Builder(this).setTitle("Add Channel").setView(wrapped(link)).setMessage("Open any verified post to discover its author's channel. Adding a subscription does not download all content.").setPositiveButton("Open link",(d,w)->openPostLink(link.getText().toString().trim())).setNeutralButton("Import package",(d,w)->pickPackage()).setNegativeButton("Cancel",null).show();}
    private void handleLaunchLink(Intent intent){
        if(intent==null||intent.getData()==null)return;
        Uri data=intent.getData();String scheme=data.getScheme();
        if(!"nevermute".equalsIgnoreCase(scheme)&&!"magnet".equalsIgnoreCase(scheme))return;
        // Preserve the launch Intent through lifecycle dispatch; the saved marker consumes it.
        String link=data.toString();
        if(link.equals(consumedLaunchLink))return;consumedLaunchLink=link;
        handler.post(()->{if(!isDestroyed()&&!isFinishing())openPostLink(link);});
    }
    private void openPostLink(String link){
        try{
            PostLinks.Parsed parsed=PostLinks.parse(link);JsonObject cached=cachedPost(parsed);
            if(cached!=null){showLinkedPost(cached);latestStatus="Opened verified cached post";if(transferStatus!=null)transferStatus.setText(latestStatus);return;}
            network.addByLink(link,p->runOnUiThread(()->{if(!isDestroyed()&&!isFinishing())showLinkedPost(p);}),this::networkError);
        }catch(Exception e){error(e);}
    }
    private JsonObject cachedPost(PostLinks.Parsed parsed){
        List<JsonObject> candidates=new ArrayList<>();synchronized(repo){for(JsonElement e:repo.posts()){
            JsonObject p=e.getAsJsonObject();
            boolean identity=parsed.hasIdentity()&&parsed.networkId.equals(ClientRepository.text(p,"network_id"))&&parsed.authorId.equals(ClientRepository.text(p,"author_id"))&&parsed.searchKey.equals(ClientRepository.text(p,"search_key"));
            boolean torrent=parsed.infohash!=null&&parsed.infohash.equalsIgnoreCase(ClientRepository.text(p,"infohash"));
            if((parsed.isMagnet()?torrent:identity)&&(!parsed.hasIdentity()||identity))candidates.add(p.deepCopy());
        }}
        for(JsonObject p:candidates){try{
            JsonObject verified=Protocol.verifyPackage(repo.packageDir(p),false);
            for(String key:new String[]{"network_id","author_id","search_key","index","public_key"})if(!ClientRepository.text(verified,key).equals(ClientRepository.text(p,key)))throw new IOException("Cached post record does not match its signed package.");
            if(parsed.hasIdentity())PostLinks.requireIdentity(verified,parsed.networkId,parsed.authorId,parsed.searchKey);
            if(p.has("lookup_record")){
                JsonObject record=p.getAsJsonObject("lookup_record"),value=record.getAsJsonObject("v");
                for(String key:new String[]{"network_id","author_id","search_key","lookup_salt"})if(!ClientRepository.text(verified,key).equals(ClientRepository.text(value,key)))throw new IOException("Cached discovery record does not match the signed post.");
                if(!ClientRepository.text(verified,"index").equals(ClientRepository.text(value,"post_index"))||!ClientRepository.text(verified,"public_key").equals(ClientRepository.text(record,"k"))||!ClientRepository.text(p,"infohash").equals(ClientRepository.text(value,"infohash")))throw new IOException("Cached discovery identity mismatch.");
            }
            return p;
        }catch(Exception ignored){}}
        return null;
    }
    private void showLinkedPost(JsonObject p){channelId=ClientRepository.text(p,"channel_id");postId=ClientRepository.text(p,"id");page="preview";render();}

    private void createNetwork(){
        LinearLayout form=vertical();EditText name=input("Network name",false,1);name.setText("NeverMute");form.addView(label("Network name"));form.addView(name);
        EditText json=input("Canonical configuration parameters",false,16);json.setTypeface(Typeface.MONOSPACE);json.setText(new GsonBuilder().setPrettyPrinting().create().toJson(Protocol.defaultNetwork()));form.addView(label("Configuration JSON"));form.addView(json);
        new AlertDialog.Builder(this).setTitle("Create Network").setView(scrollForm(form)).setPositiveButton("Create",(d,w)->{
            try{JsonObject config=JsonParser.parseString(json.getText().toString()).getAsJsonObject();config.addProperty("name",name.getText().toString().trim());
                if(!"nevermute-v1".equals(ClientRepository.text(config,"profile")))throw new IOException("This build supports the nevermute-v1 profile.");
                String id=repo.addNetwork(config);toast("New network: "+shortId(id));render();
            }catch(Exception ex){error(ex);}
        }).setNegativeButton("Cancel",null).show();
    }
    private void createChannel(){
        LinearLayout form=vertical();Spinner net=spinner(networkNames());net.setContentDescription("Network");form.addView(label("Network"));form.addView(net);
        EditText name=input("Channel name",false,1),description=input("Public channel description",false,4),password=input("Channel password · at least 8 characters",true,1);
        form.addView(label("Public name"));form.addView(name);form.addView(label("Description"));form.addView(description);form.addView(label("Channel password"));form.addView(password);
        form.addView(text("A unique signing key and root post will be created. Save an encrypted backup after creation.",12,MUTED));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Create Channel").setView(scrollForm(form)).setPositiveButton("Create",null).setNegativeButton("Cancel",null).create();dialog.setOnShowListener(v->dialog.getButton(-1).setOnClickListener(b->{
            String n=name.getText().toString().trim(),p=password.getText().toString();if(n.isEmpty()||p.length()<8){toast("Enter a name and a password of at least 8 characters.");return;}
            String networkId=ClientRepository.text(repo.networks().get(net.getSelectedItemPosition()).getAsJsonObject(),"id");dialog.dismiss();
            async("Creating key and signed root post",()->repo.createChannel(networkId,n,description.getText().toString(),p),c->{selectChannel(ClientRepository.text(c,"id"));toast("Channel created locally. Publish its root when ready.");});
        }));dialog.show();
    }

    private void showEditor(boolean fresh){
        if(!owned()){toast("Select an owned channel to create a post.");return;}
        if(editor!=null&&editor.isShowing())return;
        JsonObject draft=repo.state.getAsJsonObject("draft");
        if(fresh&&(!draft.has("channel_id")||!channelId.equals(ClientRepository.text(draft,"channel_id")))){draft=new JsonObject();repo.state.add("draft",draft);}
        draft.addProperty("active",true);draft.addProperty("channel_id",channelId);final JsonObject current=draft;
        editor=new Dialog(this);LinearLayout frame=vertical();frame.setBackgroundColor(BG);frame.setPadding(dp(18),dp(12),dp(18),dp(16));
        TextView heading=text("Create post",25,WHITE);heading.setTypeface(Typeface.DEFAULT,Typeface.BOLD);frame.addView(heading);
        frame.addView(text("Drafts stay on this device. Signing fixes the package and its index.",12,MUTED));
        ScrollView scroll=scroll();LinearLayout form=vertical();scroll.addView(form);frame.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        EditText title=draftField(form,"Title","title",1,current),shortText=draftField(form,"Short summary · 200 characters","short_preview",3,current),longText=draftField(form,"Long summary · 800 characters","long_preview",5,current),article=draftField(form,"Article · Markdown","markdown",12,current);
        if(!current.has("history"))current.addProperty("history","24");EditText history=draftField(form,"Previous-post links","history",1,current);history.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        JsonObject netConfig=repo.network(ClientRepository.text(repo.channel(channelId),"network_id")),netLimits=netConfig.getAsJsonObject("limits"),previewLimits=netConfig.getAsJsonObject("preview");
        final int maxShort=(int)ClientRepository.number(previewLimits,"short_codepoints",200),maxLong=(int)ClientRepository.number(previewLimits,"long_codepoints",800);
        TextView budget=text("Preview "+formatBytes(ClientRepository.number(netLimits,"preview_bytes",131072))+" · Config "+formatBytes(ClientRepository.number(netLimits,"config_bytes",32768))+" · README "+formatBytes(ClientRepository.number(netLimits,"readme_bytes",32768))+"\nFull article overflow is moved to content automatically.",12,ACCENT);budget.setPadding(0,dp(14),0,dp(10));form.addView(budget);
        LinearLayout picks=horizontal();picks.addView(button("Choose image",()->pick(PICK_IMAGE,"image/*",false)),new LinearLayout.LayoutParams(0,dp(46),1));picks.addView(button("Attach files",()->pick(PICK_FILES,"*/*",true)),new LinearLayout.LayoutParams(0,dp(46),1));form.addView(picks);
        if(current.has("image"))form.addView(text("Image: "+new File(ClientRepository.text(current,"image")).getName(),12,MUTED));
        if(!current.has("attachments"))current.add("attachments",new JsonArray());JsonArray attached=current.getAsJsonArray("attachments");
        for(int i=0;i<attached.size();i++){final int pos=i;File file=new File(attached.get(i).getAsString());LinearLayout row=horizontal();row.addView(text(file.getName()+" · "+formatBytes(file.length()),12,MUTED),new LinearLayout.LayoutParams(0,-2,1));row.addView(button("×",()->{attached.remove(pos);editor.dismiss();showEditor(false);}));form.addView(row);}
        LinearLayout actions=horizontal();actions.addView(button("Save draft",()->{current.addProperty("active",false);persist();editor.dismiss();toast("Draft saved. Open Create Post to resume.");}),new LinearLayout.LayoutParams(0,dp(48),1));
        actions.addView(button("Prepare signed post",()->{
            String t=title.getText().toString().trim();if(t.isEmpty()){toast("A title is required.");return;}
            if(shortText.getText().toString().codePointCount(0,shortText.length())>maxShort||longText.getText().toString().codePointCount(0,longText.length())>maxLong){toast("Short or long summary exceeds the network limit.");return;}
            List<File> files=new ArrayList<>();for(JsonElement e:attached)files.add(new File(e.getAsString()));
            int count;try{count=Integer.parseInt(history.getText().toString());if(count<0||count>1000)throw new Exception();}catch(Exception e){toast("History count must be between 0 and 1000.");return;}
            final int hc=count;final String cid=channelId;editor.dismiss();
            async("Preparing and signing publication",()->{
                Map<String,byte[]> variants=current.has("image")?makeVariants(new File(ClientRepository.text(current,"image")),netConfig):Collections.emptyMap();
                JsonObject prepared=repo.preparePost(cid,t,shortText.getText().toString(),longText.getText().toString(),article.getText().toString(),hc,files,variants);
                synchronized(repo){repo.state.add("draft",new JsonObject());JsonObject ui=repo.state.getAsJsonObject("ui");ui.addProperty("channel",cid);ui.addProperty("post",ClientRepository.text(prepared,"id"));ui.addProperty("page","preview");repo.save();}return prepared;
            },post->{repo.state.add("draft",new JsonObject());persist();postId=ClientRepository.text(post,"id");page="preview";render();toast("Signed package is ready locally.");});
        }),new LinearLayout.LayoutParams(0,dp(48),1));frame.addView(actions);editor.setContentView(frame);
        editor.setOnDismissListener(d->{handler.removeCallbacks(persistDraft);persist();});editor.show();
        resizeEditor();
    }

    private void channelSettings(){
        JsonObject c=repo.channel(channelId);if(c==null){toast("Select a channel first.");return;}
        LinearLayout form=vertical();EditText local=input("Local display name",false,1);local.setText(ClientRepository.text(c,"name"));form.addView(label("Local display name"));form.addView(local);
        List<String> f=new ArrayList<>();for(JsonElement e:repo.folders())f.add(e.getAsString());if(!f.contains(ClientRepository.text(c,"folder")))f.add(ClientRepository.text(c,"folder"));Spinner folder=spinner(f.toArray(new String[0]));folder.setContentDescription("Folder");folder.setSelection(Math.max(0,f.indexOf(ClientRepository.text(c,"folder"))));form.addView(label("Folder"));form.addView(folder);
        String[]modeLabels={"No persistent post cache","Latest N known posts","Retain for D days","All known posts"},modes={"none","latest","days","all"};Spinner mode=spinner(modeLabels);mode.setContentDescription("Cache policy");mode.setSelection(Math.max(0,Arrays.asList(modes).indexOf(ClientRepository.text(c,"cache_mode"))));form.addView(label("Post cache"));form.addView(mode);
        EditText n=input("N posts",false,1),days=input("D days",false,1),per=input("Per-post automatic cache limit · MiB",false,1),total=input("Channel cache budget · MiB",false,1),global=input("Total app cache · MiB",false,1);
        n.setText(""+ClientRepository.number(c,"cache_n",24));days.setText(""+ClientRepository.number(c,"cache_days",30));per.setText(""+(ClientRepository.number(c,"post_limit_bytes",268435456L)/1048576));total.setText(""+(ClientRepository.number(c,"cache_limit_bytes",1073741824L)/1048576));
        global.setText(""+(ClientRepository.number(repo.state,"global_cache_limit_bytes",2147483648L)/1048576));
        for(EditText e:new EditText[]{n,days,per,total,global})e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        form.addView(label("Latest post count"));form.addView(n);form.addView(label("Retention days after local download"));form.addView(days);
        CheckBox content=new CheckBox(this);content.setText("Automatically cache content");content.setTextColor(WHITE);content.setChecked(ClientRepository.bool(c,"cache_content"));form.addView(content);
        CheckBox wifi=new CheckBox(this);wifi.setText("Wi-Fi only for automatic content");wifi.setTextColor(WHITE);wifi.setChecked(!c.has("wifi_only")||ClientRepository.bool(c,"wifi_only"));form.addView(wifi);
        form.addView(label("Per-post limit · MiB"));form.addView(per);form.addView(label("Channel cache budget · MiB"));form.addView(total);form.addView(label("Total app cache · MiB"));form.addView(global);
        form.addView(button("Apply retention / free expired cache",()->async("Applying cache policy",()->{new CacheManager(repo).enforce(channelId,postId);return null;},v->toast("Cache policy applied. Owned publications and keys are protected."))));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Channel Settings").setView(scrollForm(form)).setPositiveButton("Save",null).setNegativeButton("Cancel",null).setNeutralButton("Remove subscription",(d,w)->{
            if(ClientRepository.bool(c,"owned")){toast("Owned channels are protected. Use an encrypted backup before transferring control.");return;}try{repo.removeChannel(channelId);channelId="";postId="";page="channels";render();}catch(Exception e){error(e);}
        }).create();dialog.setOnShowListener(v->dialog.getButton(-1).setOnClickListener(v2->{try{
            long postMiB=Long.parseLong(per.getText().toString()),totalMiB=Long.parseLong(total.getText().toString()),globalMiB=Long.parseLong(global.getText().toString());int nc=Integer.parseInt(n.getText().toString()),dc=Integer.parseInt(days.getText().toString());
            if(postMiB<1||totalMiB<postMiB||globalMiB<totalMiB||globalMiB>1048576||nc<1||dc<1)throw new IOException("Use positive limits: app budget ≥ channel budget ≥ one post.");
            c.addProperty("name",local.getText().toString());c.addProperty("folder",folder.getSelectedItem().toString());c.addProperty("cache_mode",modes[mode.getSelectedItemPosition()]);c.addProperty("cache_n",nc);c.addProperty("cache_days",dc);c.addProperty("cache_content",content.isChecked());c.addProperty("wifi_only",wifi.isChecked());c.addProperty("post_limit_bytes",postMiB*1048576L);c.addProperty("cache_limit_bytes",totalMiB*1048576L);repo.state.addProperty("global_cache_limit_bytes",globalMiB*1048576L);repo.save();dialog.dismiss();render();
        }catch(Exception e){error(e);}}));dialog.show();
    }

    private void createFolder(){EditText name=input("Folder name · use / for nesting",false,1);new AlertDialog.Builder(this).setTitle("New folder").setView(wrapped(name)).setPositiveButton("Create",(d,w)->{String v=name.getText().toString().trim();if(v.isEmpty())return;repo.folders().add(v);persist();render();}).setNegativeButton("Cancel",null).show();}
    private void downloads(){LinearLayout list=vertical();LinearLayout controls=horizontal();controls.addView(button("Pause all",()->{invalidateSwarmStatus(false);network.pauseAll();scheduleSwarmStatus();toast("Transfers paused.");}));controls.addView(button("Resume all",()->{invalidateSwarmStatus(false);network.resumeAll();scheduleSwarmStatus();toast("Paused transfers queued for resume.");}));list.addView(controls);if(repo.jobs().isEmpty())list.addView(empty("No transfers yet","Prepared publications are local until you choose Publish."));for(JsonElement e:repo.jobs()){JsonObject job=e.getAsJsonObject();TextView t=text(ClientRepository.text(job,"title")+"\n"+ClientRepository.text(job,"status")+"\n"+ClientRepository.text(job,"detail"),14,WHITE);t.setPadding(dp(10),dp(12),dp(10),dp(12));list.addView(t);}new AlertDialog.Builder(this).setTitle("Downloads & seeding").setView(scrollForm(list)).setPositiveButton("Close",null).show();}
    private void backups(){String[] items=owned()?new String[]{"Export encrypted channel backup","Restore encrypted backup"}:new String[]{"Restore encrypted backup"};new AlertDialog.Builder(this).setTitle("Backup / Restore").setItems(items,(d,i)->{if(items[i].startsWith("Restore"))pick(IMPORT_BACKUP,"application/json",false);else{EditText pass=input("Backup password · at least 8 characters",true,1);new AlertDialog.Builder(this).setTitle("Encrypt channel backup").setView(wrapped(pass)).setPositiveButton("Export",(dd,w)->async("Encrypting backup",()->{String encoded=repo.exportBackup(channelId,pass.getText().toString());File file=new File(getCacheDir(),"NeverMute-channel-backup.json");ClientRepository.writeAtomic(file,encoded);return file;},f->exportFile(f,"application/json",f.getName()))).setNegativeButton("Cancel",null).show();}}).show();}
    private void exportPost(JsonObject p){async("Preparing publication archive",()->repo.zipPost(p),file->exportFile(file,"application/zip",file.getName()));}
    private void exportFile(File file,String type,String name){repo.state.getAsJsonObject("ui").addProperty("export_path",file.getAbsolutePath());persist();Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType(type);i.putExtra(Intent.EXTRA_TITLE,name);startActivityForResult(i,EXPORT_FILE);}
    private void pickPackage(){pick(IMPORT_PACKAGE,"*/*",false);}
    private void pick(int code,String type,boolean multi){Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType(type);i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,multi);startActivityForResult(i,code);}
    void shareLink(JsonObject p){
        try{
            String address=PostLinks.neverMute(p),magnet=PostLinks.magnet(p);
            LinearLayout form=vertical();form.addView(text("Choose a channel address or a standard BitTorrent v2 link. Sharing a link does not publish a post.",13,MUTED));
            form.addView(label("NeverMute address"));form.addView(selectableLink(address,"NeverMute link"));
            LinearLayout own=horizontal();own.addView(button("Copy NeverMute",()->copyLink("NeverMute address",address)),new LinearLayout.LayoutParams(0,dp(44),1));own.addView(button("Share NeverMute",()->shareText(address,"Share NeverMute address")),new LinearLayout.LayoutParams(0,dp(44),1));form.addView(own);
            form.addView(label("Magnet link"));
            if(magnet==null){TextView unavailable=text("No torrent infohash is recorded for this post yet. Magnet sharing becomes available after its torrent is created.",13,AMBER);unavailable.setPadding(0,dp(6),0,dp(10));form.addView(unavailable);}
            else{
                form.addView(selectableLink(magnet,"Magnet link"));
                LinearLayout torrent=horizontal();torrent.addView(button("Copy magnet",()->copyLink("BitTorrent v2 magnet",magnet)),new LinearLayout.LayoutParams(0,dp(44),1));torrent.addView(button("Share magnet",()->shareText(magnet,"Share magnet link")),new LinearLayout.LayoutParams(0,dp(44),1));form.addView(torrent);
                String both=PostLinks.shareText(p);LinearLayout combined=horizontal();combined.addView(button("Copy both",()->copyLink("NeverMute post links",both)),new LinearLayout.LayoutParams(0,dp(44),1));combined.addView(button("Share both",()->shareText(both,"Share post links")),new LinearLayout.LayoutParams(0,dp(44),1));form.addView(combined);
            }
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Share post links").setView(scrollForm(form)).setPositiveButton("Close",null).create();manageDialog(dialog);dialog.show();
        }catch(Exception e){error(e);}
    }
    private TextView selectableLink(String value,String description){TextView t=text(value,12,WHITE);t.setTypeface(Typeface.MONOSPACE);t.setTextIsSelectable(true);t.setContentDescription(description);t.setPadding(dp(10),dp(10),dp(10),dp(10));t.setBackground(shape(CARD,8));return t;}
    private void copyLink(String label,String value){android.content.ClipboardManager cb=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);cb.setPrimaryClip(ClipData.newPlainText(label,value));toast("Copied "+label);}
    private void shareText(String value,String chooserTitle){Intent share=new Intent(Intent.ACTION_SEND);share.setType("text/plain");share.putExtra(Intent.EXTRA_TEXT,value);startActivity(Intent.createChooser(share,chooserTitle));}
    private void manageDialog(Dialog dialog){progressWindows.add(dialog);dialog.setOnDismissListener(d->progressWindows.remove(dialog));}
    private void refresh(){if(channelId.isEmpty()){toast("Select a channel first.");return;}network.refreshChannel(channelId,this::networkProgress,this::networkError);}
    private void networkProgress(String value){runOnUiThread(()->{if(isDestroyed()||isFinishing())return;latestStatus=value;if(transferStatus!=null)transferStatus.setText(value);});}
    private void networkError(Exception e){runOnUiThread(()->{if(isDestroyed()||isFinishing())return;error(e);render();});}

    @Override protected void onActivityResult(int code,int result,Intent data){super.onActivityResult(code,result,data);if(result!=RESULT_OK||data==null)return;
        Uri uri=data.getData();
        if(code==IMPORT_PACKAGE&&uri!=null){async("Importing and verifying package",()->{try(InputStream in=getContentResolver().openInputStream(uri)){return repo.importZip(in);}},p->{channelId=ClientRepository.text(p,"channel_id");postId=ClientRepository.text(p,"id");page="preview";render();});}
        else if(code==EXPORT_FILE&&uri!=null){String path=ClientRepository.text(repo.state.getAsJsonObject("ui"),"export_path");async("Saving file",()->{try(InputStream in=new FileInputStream(path);OutputStream out=getContentResolver().openOutputStream(uri)){copy(in,out,Long.MAX_VALUE);}return null;},v->toast("File saved."));}
        else if(code==IMPORT_BACKUP&&uri!=null){EditText password=input("Backup password",true,1);new AlertDialog.Builder(this).setTitle("Restore channel backup").setView(wrapped(password)).setMessage("Use only one active publishing device per channel. A restored backup may be older than the latest published post.").setPositiveButton("Restore",(d,w)->async("Restoring encrypted backup",()->{ByteArrayOutputStream out=new ByteArrayOutputStream();try(InputStream in=getContentResolver().openInputStream(uri)){copy(in,out,4194304);}return repo.restoreBackup(out.toString("UTF-8"),password.getText().toString());},c->{selectChannel(ClientRepository.text(c,"id"));toast("Channel restored. Refresh before publishing.");})).setNegativeButton("Cancel",null).show();}
        else if(code==PICK_FILES||code==PICK_IMAGE){List<Uri> uris=new ArrayList<>();if(data.getClipData()!=null)for(int i=0;i<data.getClipData().getItemCount();i++)uris.add(data.getClipData().getItemAt(i).getUri());else if(uri!=null)uris.add(uri);
            async("Importing selected files",()->{List<File>files=new ArrayList<>();for(Uri u:uris){String name=displayName(u).replaceAll("[^A-Za-z0-9._-]","_");if(name.isEmpty())name="attachment";File folder=new File(repo.rootDir,"draft-files/"+UUID.randomUUID());folder.mkdirs();File f=new File(folder,name);try(InputStream in=getContentResolver().openInputStream(u);OutputStream out=new FileOutputStream(f)){copy(in,out,1073741824L);}files.add(f);}return files;},files->{JsonObject draft=repo.state.getAsJsonObject("draft");if(code==PICK_IMAGE&&!files.isEmpty())draft.addProperty("image",files.get(0).getAbsolutePath());else{if(!draft.has("attachments"))draft.add("attachments",new JsonArray());for(File f:files)draft.getAsJsonArray("attachments").add(f.getAbsolutePath());}persist();if(editor!=null)editor.dismiss();showEditor(false);});
        }
    }

    private Map<String,byte[]>makeVariants(File source,JsonObject config)throws Exception{
        BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;BitmapFactory.decodeFile(source.getAbsolutePath(),bounds);
        if(bounds.outWidth<=0||bounds.outHeight<=0)throw new IOException("The selected image cannot be decoded.");
        BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=1;while(Math.max(bounds.outWidth,bounds.outHeight)/options.inSampleSize>2048)options.inSampleSize*=2;
        Bitmap original=BitmapFactory.decodeFile(source.getAbsolutePath(),options);if(original==null)throw new IOException("The image could not be read.");
        try{int orientation=new ExifInterface(source.getAbsolutePath()).getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL);Matrix m=new Matrix();if(orientation==ExifInterface.ORIENTATION_ROTATE_90)m.postRotate(90);else if(orientation==ExifInterface.ORIENTATION_ROTATE_180)m.postRotate(180);else if(orientation==ExifInterface.ORIENTATION_ROTATE_270)m.postRotate(270);if(!m.isIdentity()){Bitmap turned=Bitmap.createBitmap(original,0,0,original.getWidth(),original.getHeight(),m,true);original.recycle();original=turned;}}catch(IOException ignored){}
        JsonObject rules=config.getAsJsonObject("preview");String formats=rules.getAsJsonArray("formats").toString();String extension=formats.contains("image/jpeg")?"jpg":formats.contains("image/webp")?"webp":"png";
        Bitmap.CompressFormat format="jpg".equals(extension)?Bitmap.CompressFormat.JPEG:"webp".equals(extension)?Bitmap.CompressFormat.WEBP:Bitmap.CompressFormat.PNG;
        Map<String,byte[]> result=new LinkedHashMap<>();String[]names={"small","medium","large"};
        for(int i=0;i<3;i++){JsonObject limit=rules.getAsJsonObject("images").getAsJsonObject(names[i]);int maximum=(int)ClientRepository.number(limit,"max_bytes",49152);float ratio=Math.min(1f,Math.min((float)ClientRepository.number(limit,"max_width",640)/original.getWidth(),(float)ClientRepository.number(limit,"max_height",640)/original.getHeight()));int width=Math.max(1,Math.round(original.getWidth()*ratio)),height=Math.max(1,Math.round(original.getHeight()*ratio));Bitmap scaled=Bitmap.createScaledBitmap(original,width,height,true);byte[]bytes=null;
            for(int quality=90;quality>=30;quality-=10){ByteArrayOutputStream out=new ByteArrayOutputStream();scaled.compress(format,quality,out);bytes=out.toByteArray();if(bytes.length<=maximum)break;}
            if(scaled!=original)scaled.recycle();if(bytes==null||bytes.length>maximum)throw new IOException("Image cannot fit the preview budget; choose a simpler image.");result.put(names[i]+"."+extension,bytes);
        }original.recycle();return result;
    }

    private TextView markdown(String source){SpannableStringBuilder out=new SpannableStringBuilder();String[]lines=source.split("\n",-1);for(String line:lines){int start=out.length();String clean=line;int heading=0;while(heading<line.length()&&line.charAt(heading)=='#')heading++;if(heading>0&&heading<7&&line.length()>heading&&line.charAt(heading)==' ')clean=line.substring(heading+1);out.append(clean).append('\n');if(heading>0){out.setSpan(new android.text.style.StyleSpan(Typeface.BOLD),start,out.length(),0);out.setSpan(new android.text.style.RelativeSizeSpan(heading==1?1.5f:1.2f),start,out.length(),0);}}TextView t=text("",16,WHITE);t.setText(out);t.setLineSpacing(dp(5),1f);t.setTextIsSelectable(true);return t;}
    private EditText draftField(LinearLayout parent,String title,String key,int lines,JsonObject draft){parent.addView(label(title));EditText e=input(title,false,lines);e.setText(ClientRepository.text(draft,key));e.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int c,int f){}public void onTextChanged(CharSequence s,int a,int before,int count){draft.addProperty(key,s.toString());handler.removeCallbacks(persistDraft);handler.postDelayed(persistDraft,400);}public void afterTextChanged(Editable ignored){}});parent.addView(e);return e;}
    private void saveSelection(){if(repo==null)return;JsonObject ui=repo.state.getAsJsonObject("ui");ui.addProperty("channel",channelId);ui.addProperty("post",postId);ui.addProperty("page",page);persist();}
    private void persist(){try{repo.save();}catch(Exception e){android.util.Log.e("NeverMute","State save failed");}}
    private boolean owned(){return repo!=null&&ClientRepository.bool(repo.channel(channelId),"owned");}
    private <T>void async(String title,Work<T>work,Consumer<T>done){ProgressDialog wait=new ProgressDialog(this);wait.setMessage(title+"…");wait.setCancelable(false);progressWindows.add(wait);wait.show();repo.worker.execute(()->{try{T result=work.run();runOnUiThread(()->{dismissSafely(wait);progressWindows.remove(wait);if(!isFinishing()&&!isDestroyed())done.accept(result);});}catch(Exception e){runOnUiThread(()->{dismissSafely(wait);progressWindows.remove(wait);if(!isFinishing()&&!isDestroyed())error(e);});}});}
    private static void dismissSafely(Dialog dialog){try{dialog.dismiss();}catch(RuntimeException ignored){}}
    private interface Work<T>{T run()throws Exception;}
    private void error(Exception e){AlertDialog dialog=new AlertDialog.Builder(this).setTitle("NeverMute").setMessage(message(e)).setPositiveButton("Close",null).create();manageDialog(dialog);dialog.show();}
    private static String message(Throwable e){String m=e.getMessage();return m==null?e.getClass().getSimpleName():m;}
    private void toast(String value){Toast.makeText(this,value,Toast.LENGTH_LONG).show();}
    private int dp(float value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private LinearLayout vertical(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private LinearLayout horizontal(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.HORIZONTAL);return l;}
    private LinearLayout pane(){LinearLayout l=vertical();l.setPadding(dp(10),dp(12),dp(10),dp(10));l.setBackground(shape(PANEL,14));return l;}
    private View divider(){View v=new View(this);v.setLayoutParams(new LinearLayout.LayoutParams(dp(10),-1));return v;}
    private ScrollView scroll(){ScrollView s=new ScrollView(this);s.setFillViewport(false);s.setClipToPadding(false);return s;}
    private ScrollView persistentScroll(String key){ScrollView s=scroll();visiblePaneScrolls.put(key,s);JsonObject ui=repo.state.getAsJsonObject("ui");int y=(int)ClientRepository.number(ui,"scroll_"+key,0);s.setOnScrollChangeListener((v,x,newY,oldX,oldY)->{if(visiblePaneScrolls.get(key)==s)ui.addProperty("scroll_"+key,newY);});s.post(()->{if(visiblePaneScrolls.get(key)==s)s.scrollTo(0,y);});return s;}
    private View dragDivider(View left,View right,int leftIndex,int rightIndex){
        View grip=divider();if((leftIndex==1&&postsCollapsed)||(rightIndex==1&&postsCollapsed)||(rightIndex==2&&channelsCollapsed))return grip;
        grip.setBackgroundColor(LINE);grip.setContentDescription(leftIndex==0?"Resize preview and posts":"Resize posts and channels");final LinearLayout paneBody=body;
        grip.setOnTouchListener(new View.OnTouchListener(){float startX,leftWeight,rightWeight;public boolean onTouch(View v,MotionEvent event){
            if(body!=paneBody||left.getParent()!=paneBody||right.getParent()!=paneBody||expandedPaneWeights==null)return false;
            int action=event.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){startX=event.getRawX();leftWeight=expandedPaneWeights[leftIndex];rightWeight=expandedPaneWeights[rightIndex];return true;}
            if(action==MotionEvent.ACTION_MOVE){float total=leftWeight+rightWeight,minLeft=dp(leftIndex==0?260:160)/(float)paneContentWidth(),minRight=dp(160)/(float)paneContentWidth();if(minLeft+minRight>total){float scale=total/(minLeft+minRight);minLeft*=scale;minRight*=scale;}float next=Math.max(minLeft,Math.min(total-minRight,leftWeight+(event.getRawX()-startX)/paneContentWidth()));expandedPaneWeights[leftIndex]=next;expandedPaneWeights[rightIndex]=total-next;applyPaneWidths(paneBody);return true;}
            if(action==MotionEvent.ACTION_UP){savePaneWeights();return true;}
            if(action==MotionEvent.ACTION_CANCEL){expandedPaneWeights[leftIndex]=leftWeight;expandedPaneWeights[rightIndex]=rightWeight;applyPaneWidths(paneBody);return true;}return true;
        }});return grip;
    }
    private void resizeEditor(){if(editor!=null&&editor.isShowing()){Window w=editor.getWindow();if(w!=null){w.setBackgroundDrawableResource(android.R.color.transparent);w.setLayout(Math.min(getResources().getDisplayMetrics().widthPixels-dp(20),dp(960)),(int)(getResources().getDisplayMetrics().heightPixels*.92));w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);}}}
    private ScrollView scrollForm(View v){ScrollView s=scroll();s.setBackgroundColor(BG);LinearLayout holder=vertical();holder.setPadding(dp(20),dp(8),dp(20),dp(15));holder.addView(v);s.addView(holder);return s;}
    private View wrapped(View v){LinearLayout l=vertical();l.setPadding(dp(20),dp(8),dp(20),dp(8));l.addView(v);return l;}
    private TextView text(String value,float sp,int color){TextView t=new TextView(this);t.setText(value);t.setTextSize(sp);t.setTextColor(color);return t;}
    private TextView label(String value){TextView t=text(value,12,MUTED);t.setPadding(0,dp(14),0,dp(6));return t;}
    private View sectionTitle(String title,String subtitle){LinearLayout l=vertical();l.setPadding(dp(4),0,dp(4),dp(14));TextView t=text(title,21,WHITE);t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);l.addView(t);l.addView(text(subtitle,11,MUTED));return l;}
    private View empty(String title,String detail){LinearLayout l=vertical();l.setPadding(dp(14),dp(36),dp(14),dp(20));l.addView(text(title,22,WHITE));TextView sub=text(detail,14,MUTED);sub.setPadding(0,dp(12),0,0);l.addView(sub);return l;}
    private Button button(String value,Runnable action){Button b=new Button(this);b.setText(value);b.setTextSize(12);b.setTextColor(ACCENT);b.setAllCaps(false);b.setMinHeight(dp(40));b.setMinimumHeight(dp(40));b.setPadding(dp(10),0,dp(10),0);b.setBackground(shape(0xff193544,8));b.setOnClickListener(v->action.run());LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,dp(42));lp.setMargins(dp(2),dp(3),dp(2),dp(3));b.setLayoutParams(lp);return b;}
    private EditText input(String hint,boolean secret,int lines){EditText e=new EditText(this);e.setTextColor(WHITE);e.setHintTextColor(MUTED);e.setTextSize(15);e.setHint(hint);e.setContentDescription(hint);e.setPadding(dp(12),dp(10),dp(12),dp(10));e.setBackground(shape(CARD,8));e.setGravity(Gravity.TOP);e.setMinLines(Math.min(lines,8));e.setMaxLines(lines>1?30:1);e.setInputType(secret?android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD:android.text.InputType.TYPE_CLASS_TEXT|(lines>1?android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE:0));return e;}
    private Spinner spinner(String[]values){Spinner s=new Spinner(this);ArrayAdapter<String>a=new ArrayAdapter<String>(this,android.R.layout.simple_spinner_item,values){@Override public View getView(int p,View c,android.view.ViewGroup parent){TextView v=(TextView)super.getView(p,c,parent);v.setTextColor(WHITE);v.setPadding(dp(10),dp(12),dp(10),dp(12));return v;}};a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);s.setAdapter(a);s.setBackground(shape(CARD,8));return s;}
    private String[]networkNames(){String[]items=new String[repo.networks().size()];for(int i=0;i<items.length;i++){JsonObject n=repo.networks().get(i).getAsJsonObject();items[i]=ClientRepository.value(n.getAsJsonObject("config"),"name","Network")+" · "+shortId(ClientRepository.text(n,"id"));}return items;}
    private GradientDrawable shape(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
    private static String shortId(String value){return value.length()>16?value.substring(0,8)+"…"+value.substring(value.length()-6):value;}
    private static String formatBytes(long value){if(value>=1073741824)return String.format(Locale.US,"%.1f GiB",value/1073741824d);if(value>=1048576)return String.format(Locale.US,"%.1f MiB",value/1048576d);if(value>=1024)return String.format(Locale.US,"%.1f KiB",value/1024d);return value+" B";}
    private String displayName(Uri uri){try(Cursor c=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())return c.getString(0);}catch(Exception ignored){}return "attachment";}
    private static void copy(InputStream in,OutputStream out,long limit)throws IOException{byte[]b=new byte[32768];long total=0;int n;while((n=in.read(b))!=-1){total+=n;if(total>limit)throw new IOException("Selected file exceeds this operation's local size limit.");out.write(b,0,n);}}
}

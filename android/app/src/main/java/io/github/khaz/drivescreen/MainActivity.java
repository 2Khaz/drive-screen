package io.github.khaz.drivescreen;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.ComponentName;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Rational;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.RepeatModeUtil;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import androidx.media3.ui.PlayerView;
import com.google.common.util.concurrent.ListenableFuture;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@UnstableApi
public final class MainActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private AppApi api;
    private MediaController controller;
    private ListenableFuture<MediaController> controllerFuture;
    private LinearLayout root, top, bottom;
    private PlayerView playerView;
    private TextView status, nowPlaying;
    private Button connectButton;
    private Spinner sourcePicker;
    private EditText search;
    private ArrayAdapter<String> sources, rows;
    private final List<JSONObject> files = new ArrayList<>(), playlists = new ArrayList<>(), displayed = new ArrayList<>();
    private final Map<String, JSONObject> byId = new HashMap<>();
    private boolean loading, polling, resumed, loaded;
    private final Runnable poll = () -> pollPair();

    @Override public void onCreate(Bundle state) {
        super.onCreate(state); api = AppApi.get(this); buildUi();
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView text(String value, int size) { TextView v = new TextView(this); v.setText(value); v.setTextSize(size); v.setTextColor(0xffeeeaf8); v.setPadding(dp(8), dp(8), dp(8), dp(8)); return v; }
    private Button button(String title, LinearLayout parent, Runnable action) { Button b = new Button(this); b.setText(title); b.setAllCaps(false); b.setOnClickListener(v -> action.run()); parent.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1)); return b; }
    private LinearLayout row(LinearLayout parent) { LinearLayout line = new LinearLayout(this); line.setOrientation(LinearLayout.HORIZONTAL); parent.addView(line, new LinearLayout.LayoutParams(-1, -2)); return line; }
    private void buildUi() {
        root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(0xff13131c); setContentView(root);
        root.setOnApplyWindowInsetsListener((v, insets) -> { if (isInPictureInPictureMode()) v.setPadding(0,0,0,0); else v.setPadding(insets.getSystemWindowInsetLeft()+dp(8),insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight()+dp(8),insets.getSystemWindowInsetBottom()); return insets; });
        top = new LinearLayout(this); top.setOrientation(LinearLayout.VERTICAL); root.addView(top);
        top.addView(text("Drive Screen", 25));
        status = text("Discord로 연결하면 Drive 파일과 재생목록을 불러옵니다.", 13); top.addView(status);
        LinearLayout account = row(top); connectButton=button("Discord 연결", account, this::startPair); button("새로고침", account, this::refreshLibrary); button("메뉴", account, this::menu);
        playerView = new PlayerView(this); playerView.setDefaultArtwork(getDrawable(io.github.khaz.drivescreen.R.drawable.ic_drive_screen));
        playerView.setShowShuffleButton(true); playerView.setRepeatToggleModes(RepeatModeUtil.REPEAT_TOGGLE_MODE_ONE | RepeatModeUtil.REPEAT_TOGGLE_MODE_ALL);
        playerView.setKeepContentOnPlayerReset(true);
        root.addView(playerView, new LinearLayout.LayoutParams(-1, dp(230)));
        bottom = new LinearLayout(this); bottom.setOrientation(LinearLayout.VERTICAL); root.addView(bottom, new LinearLayout.LayoutParams(-1, 0, 1));
        nowPlaying = text("파일을 골라 주세요", 17); bottom.addView(nowPlaying);
        LinearLayout tools = row(bottom); button("작은 창(PiP)", tools, this::enterPip); button("웹 플레이어", tools, () -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.PLAYER_URL))));
        sourcePicker = new Spinner(this); sources = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, new ArrayList<>()); sources.add("미디어 보관함"); sourcePicker.setAdapter(sources); bottom.addView(sourcePicker);
        sourcePicker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() { public void onNothingSelected(AdapterView<?> p) {} public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { renderFiles(); } });
        search = new EditText(this); search.setSingleLine(true); search.setHint("파일 검색"); search.setTextColor(0xffeeeaf8); bottom.addView(search);
        search.addTextChangedListener(new TextWatcher() { public void beforeTextChanged(CharSequence s,int start,int count,int after){} public void onTextChanged(CharSequence s,int start,int before,int count){ renderFiles(); } public void afterTextChanged(Editable s){} });
        bottom.addView(text("파일을 길게 누르면 재생목록에 담을 수 있습니다. 전체 반복은 기본으로 켜져 있습니다.", 12));
        ListView list = new ListView(this); rows = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<>()); list.setAdapter(rows); bottom.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        list.setOnItemClickListener((p,v,pos,id) -> play(displayed.get(pos)));
        list.setOnItemLongClickListener((p,v,pos,id) -> { fileMenu(displayed.get(pos)); return true; });
    }
    @Override protected void onStart() {
        super.onStart();
        ListenableFuture<MediaController> future = new MediaController.Builder(this, new SessionToken(this, new ComponentName(this, PlaybackService.class))).buildAsync();
        controllerFuture = future;
        future.addListener(() -> {
            if (controllerFuture != future) return;
            try {
                controller = future.get(); playerView.setPlayer(controller);
                controller.addListener(new Player.Listener() {
                    @Override public void onEvents(Player player, Player.Events events) { updatePlaying(); }
                    @Override public void onPlayerError(PlaybackException error) { status.setText("재생 연결이 끊겼습니다. 네트워크를 확인하고 파일을 다시 눌러 주세요."); }
                }); updatePlaying();
            } catch (Exception error) { status.setText("재생 서비스를 열지 못했습니다. 앱을 다시 열어 주세요."); }
        }, this::runOnUiThread);
    }
    private void updateConnection() { connectButton.setText(api.connected()?"연결됨":"Discord 연결");connectButton.setEnabled(!api.connected()); }
    @Override protected void onResume() { super.onResume(); resumed = true; updateConnection();pollPair(); if (api.connected() && !loaded) refreshLibrary(); }
    @Override protected void onPause() { resumed = false; handler.removeCallbacks(poll); super.onPause(); }
    @Override protected void onStop() {
        playerView.setPlayer(null); controller = null;
        if (controllerFuture != null) MediaController.releaseFuture(controllerFuture);
        controllerFuture = null; super.onStop();
    }
    @Override protected void onDestroy() { handler.removeCallbacksAndMessages(null); network.shutdownNow(); super.onDestroy(); }
    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); setIntent(intent); if (resumed) pollPair(); }
    private void updatePlaying() {
        if (controller == null) return;
        CharSequence title = controller.getMediaMetadata().title;
        nowPlaying.setText(title == null ? "파일을 골라 주세요" : title);
        if (Build.VERSION.SDK_INT >= 31 && supportsPip()) setPictureInPictureParams(new PictureInPictureParams.Builder().setAspectRatio(new Rational(16,9)).setAutoEnterEnabled(controller.isPlaying()).build());
    }
    private boolean supportsPip() { return getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE); }
    private void enterPip() {
        if (!supportsPip()) { toast("이 기기는 작은 창을 지원하지 않습니다. 화면을 끄고 소리는 계속 들을 수 있습니다."); return; }
        if (controller == null || controller.getCurrentMediaItem() == null) { toast("파일을 먼저 재생해 주세요."); return; }
        Rect bounds = new Rect(); playerView.getGlobalVisibleRect(bounds);
        try { enterPictureInPictureMode(new PictureInPictureParams.Builder().setAspectRatio(new Rational(16,9)).setSourceRectHint(bounds).build()); }
        catch (Exception error) { toast("이 기기에서는 작은 창을 열 수 없습니다."); }
    }
    @Override protected void onUserLeaveHint() { super.onUserLeaveHint(); if (Build.VERSION.SDK_INT < 31 && supportsPip() && controller != null && controller.isPlaying()) enterPip(); }
    @Override public void onPictureInPictureModeChanged(boolean inPip, Configuration config) {
        super.onPictureInPictureModeChanged(inPip, config);
        top.setVisibility(inPip ? View.GONE : View.VISIBLE); bottom.setVisibility(inPip ? View.GONE : View.VISIBLE);
        playerView.setUseController(!inPip);
        playerView.setLayoutParams(new LinearLayout.LayoutParams(-1, inPip ? -1 : dp(230)));
        root.requestApplyInsets();
    }
    private void toast(String value) { Toast.makeText(this, value, Toast.LENGTH_LONG).show(); }
    private JSONObject pending() {
        try { JSONObject p = new JSONObject(api.store.get("pair")); return p.optLong("expires") > System.currentTimeMillis() ? p : null; }
        catch (Exception error) { return null; }
    }
    private void startPair() {
        try {
            JSONObject pair = pending();
            if (pair == null) {
                String verifier = NativeRules.random();
                pair = new JSONObject().put("ticket", NativeRules.random()).put("verifier", verifier).put("challenge", NativeRules.challenge(verifier)).put("expires", System.currentTimeMillis()+10*60000);
                api.store.put("pair", pair.toString());
            }
            status.setText("연결 코드 " + pair.getString("ticket").substring(0,8) + " · 브라우저에서 승인한 뒤 앱으로 돌아와 주세요.");
            String url = BuildConfig.PLAYER_URL + "#native=" + pair.getString("ticket") + "&challenge=" + pair.getString("challenge");
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception error) { toast("앱 연결을 시작하지 못했습니다."); }
    }
    private void pollPair() {
        handler.removeCallbacks(poll);
        JSONObject pair = pending(); if (!resumed || polling || pair == null) return;
        polling = true;
        network.execute(() -> {
            boolean approved = false; String message = null;
            try {
                JSONObject login = api.redeem(pair.getString("ticket"), pair.getString("verifier"));
                api.saveSession(login.getString("session")); api.store.put("pair", ""); approved = true;
            } catch (AppApi.Failure error) { if (error.status != 401) message = error.getMessage(); }
            catch (Exception error) { message = "연결 상태를 확인해 주세요."; }
            boolean done = approved; String result = message;
            runOnUiThread(() -> {
                polling = false; if (isDestroyed()) return;
                if (done) { loaded = false; refreshLibrary(); }
                else if (resumed) { status.setText(result == null ? "코드 " + pair.optString("ticket").substring(0,8) + " · 브라우저에서 승인한 뒤 2분 안에 돌아와 주세요." : result); handler.postDelayed(poll, 2000); }
            });
        });
    }
    private void refreshLibrary() {
        if (!api.connected()) { status.setText("Discord 연결을 눌러 본인의 계정으로 승인해 주세요."); return; }
        if (loading) return; loading = true; status.setText("Drive 목록을 불러오는 중…");
        network.execute(() -> {
            try {
                JSONObject data = api.bootstrap();
                runOnUiThread(() -> {
                    loading = false; if (isDestroyed()) return;
                    int selected = sourcePicker.getSelectedItemPosition(); files.clear(); playlists.clear(); byId.clear(); sources.clear(); sources.add("미디어 보관함");
                    JSONArray fileData = data.optJSONArray("files"), listData = data.optJSONArray("playlists");
                    if (fileData != null) for (int i=0;i<fileData.length();i++) { JSONObject f=fileData.optJSONObject(i); if (f!=null && NativeRules.fileId(f.optString("id"))) { files.add(f); byId.put(f.optString("id"),f); } }
                    if (listData != null) for (int i=0;i<listData.length();i++) { JSONObject p=listData.optJSONObject(i); if(p!=null){playlists.add(p);sources.add(p.optString("name"));} }
                    sourcePicker.setSelection(Math.max(0, Math.min(selected, sources.getCount()-1)));
                    loaded = true;updateConnection(); status.setText("Drive 연결됨 · " + data.optJSONObject("user").optString("name") + (api.remembered()?" · 자동 로그인":"") + " · " + files.size() + "개"); renderFiles();
                });
            } catch (Exception error) { runOnUiThread(() -> { loading=false; if(!isDestroyed()){updateConnection();status.setText(error.getMessage()==null?"목록을 불러오지 못했습니다.":error.getMessage());} }); }
        });
    }
    private JSONObject selectedList() { int pos=sourcePicker.getSelectedItemPosition()-1; return pos>=0&&pos<playlists.size()?playlists.get(pos):null; }
    private List<JSONObject> queueFiles() {
        JSONObject list = selectedList(); if (list == null) return new ArrayList<>(files);
        List<JSONObject> result = new ArrayList<>(); JSONArray ids = list.optJSONArray("items");
        if(ids!=null)for(int i=0;i<ids.length();i++){JSONObject f=byId.get(ids.optString(i));if(f!=null)result.add(f);} return result;
    }
    private void renderFiles() {
        if (rows == null || search == null) return;
        String query = search.getText().toString().trim().toLowerCase(java.util.Locale.ROOT); rows.clear(); displayed.clear();
        for(JSONObject file:queueFiles())if(file.optString("name").toLowerCase(java.util.Locale.ROOT).contains(query)){displayed.add(file);rows.add(file.optString("name"));}
    }
    private void play(JSONObject selected) {
        if(controller==null){toast("재생 서비스를 준비 중입니다. 잠시 후 다시 눌러 주세요.");return;}
        List<MediaItem> items=new ArrayList<>();int start=0;
        for(JSONObject file:queueFiles()){
            String id=file.optString("id");if(id.equals(selected.optString("id")))start=items.size();
            items.add(new MediaItem.Builder().setMediaId(id).setUri("drivescreen:///"+id).setMimeType("audio".equals(file.optString("kind"))?"audio/mpeg":"video/mp4").setMediaMetadata(new MediaMetadata.Builder().setTitle(file.optString("name")).setArtist("Drive Screen").build()).build());
        }
        if(items.isEmpty())return;controller.setMediaItems(items,start,C.TIME_UNSET);controller.prepare();controller.play();
    }
    private void menu() {
        List<String> choices = new ArrayList<>(); choices.add("새 재생목록");
        if(selectedList()!=null){choices.add("현재 목록 이름 변경");choices.add("현재 목록 삭제");} choices.add("로그아웃");
        new AlertDialog.Builder(this).setItems(choices.toArray(new String[0]),(d,i)->{
            String action=choices.get(i); JSONObject list=selectedList();
            if(action.equals("새 재생목록")) editList(null);
            else if(action.equals("현재 목록 이름 변경"))editList(list);
            else if(action.equals("현재 목록 삭제"))new AlertDialog.Builder(this).setMessage("이 재생목록을 삭제하시겠어요?").setNegativeButton("취소",null).setPositiveButton("삭제",(x,y)->mutate("playlists/"+list.optString("id"),"DELETE",null)).show();
            else {
                if(controller!=null){controller.stop();controller.clearMediaItems();}
                network.execute(()->{try{api.logout();runOnUiThread(()->{loaded=false;files.clear();playlists.clear();byId.clear();sources.clear();sources.add("미디어 보관함");renderFiles();updateConnection();status.setText("로그아웃했습니다.");});}catch(Exception error){runOnUiThread(()->toast("로그아웃을 완료하지 못했습니다."));}});
            }
        }).show();
    }
    private void editList(JSONObject list) {
        if(!api.connected()){toast("먼저 Discord로 연결해 주세요.");return;}
        EditText name=new EditText(this);name.setSingleLine(true);if(list!=null)name.setText(list.optString("name"));
        new AlertDialog.Builder(this).setTitle(list==null?"새 재생목록":"목록 이름 변경").setView(name).setNegativeButton("취소",null).setPositiveButton("저장",(d,w)->{
            try{String value=name.getText().toString().trim();if(value.isEmpty()){toast("이름을 입력해 주세요.");return;}JSONObject body=new JSONObject().put("name",value).put("items",list==null?new JSONArray():list.optJSONArray("items"));mutate(list==null?"playlists":"playlists/"+list.optString("id"),list==null?"POST":"PUT",body);}catch(Exception error){toast("목록을 저장하지 못했습니다.");}
        }).show();
    }
    private void fileMenu(JSONObject file) {
        String[] choices=selectedList()==null?new String[]{"재생목록에 담기"}:new String[]{"재생목록에 담기","현재 목록에서 빼기"};
        new AlertDialog.Builder(this).setTitle(file.optString("name")).setItems(choices,(d,which)->{
            if(which==1){changeItems(selectedList(),file.optString("id"),false);return;}
            if(playlists.isEmpty()){toast("메뉴에서 새 재생목록을 먼저 만들어 주세요.");return;}
            String[] names=new String[playlists.size()];for(int i=0;i<names.length;i++)names[i]=playlists.get(i).optString("name");
            new AlertDialog.Builder(this).setTitle("담을 재생목록").setItems(names,(x,index)->changeItems(playlists.get(index),file.optString("id"),true)).show();
        }).show();
    }
    private void changeItems(JSONObject list,String id,boolean add) {
        try{JSONArray old=list.optJSONArray("items"),items=new JSONArray();boolean found=false;if(old!=null)for(int i=0;i<old.length();i++){String item=old.optString(i);if(item.equals(id)){found=true;if(add)items.put(item);}else items.put(item);}if(add&&!found)items.put(id);mutate("playlists/"+list.optString("id"),"PUT",new JSONObject().put("name",list.optString("name")).put("items",items));}catch(Exception error){toast("목록을 저장하지 못했습니다.");}
    }
    private void mutate(String path,String method,JSONObject body) {
        network.execute(()->{try{api.request(path,method,body);runOnUiThread(this::refreshLibrary);}catch(Exception error){runOnUiThread(()->toast(error.getMessage()==null?"저장하지 못했습니다.":error.getMessage()));}});
    }
}

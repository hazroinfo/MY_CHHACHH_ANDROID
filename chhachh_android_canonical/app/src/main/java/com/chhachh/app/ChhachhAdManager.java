package com.chhachh.app;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.webkit.WebView;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdLoader;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MobileAds;
import com.google.android.gms.ads.nativead.MediaView;
import com.google.android.gms.ads.nativead.NativeAd;
import com.google.android.gms.ads.nativead.NativeAdView;
import com.google.android.ump.ConsentInformation;
import com.google.android.ump.ConsentRequestParameters;
import com.google.android.ump.UserMessagingPlatform;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Native SDK rendering for the canonical website's in-feed ad slots. */
public final class ChhachhAdManager {
    private static final String CONFIG = "https://chhachh.com/api/android/ad-config";
    private static final String PUBLISHER = "ca-app-pub-9541416611227313/";
    private static final String TEST_ID = "ca-app-pub-3940256099942544/2247696110";
    private static final int MAX_VISIBLE=2, MAX_CACHED=6;
    private final Activity activity;
    private final FrameLayout root;
    private final WebView web;
    private final ConsentInformation consent;
    private final Map<String,Slot> slots=new LinkedHashMap<>();
    private final Map<String,String> units=new HashMap<>();
    private List<Rect> latest=new ArrayList<>();
    private boolean installed,active,destroyed,documentReady,consentStarted,consentShowing,
        consentFinished,initializing,sdkReady,fetching,configEnabled;
    private long configUntil;
    private static final class Rect {
        String id,area; float x,y,w,h,vw,vh;
    }
    private static final class Slot {
        String id,unit; NativeAd ad; NativeAdView view;
        Slot(String id,String unit){this.id=id;this.unit=unit;}
    }

    public ChhachhAdManager(Activity a,FrameLayout r,WebView w){
        activity=a;root=r;web=w;
        root.addView(web,new FrameLayout.LayoutParams(-1,-1));
        consent=UserMessagingPlatform.getConsentInformation(a);
    }

    // Origin-scoped document-start injection: the site sees one native bridge,
    // while the website's own ChhachhNativeAds object remains its callback owner.
    public void installBridge(){
        if(!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
           !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))return;
        Set<String> origins=new HashSet<>(Arrays.asList("https://chhachh.com","https://www.chhachh.com"));
        WebViewCompat.addWebMessageListener(web,"ChhachhAdTransport",origins,(view,msg,origin,mainFrame,reply)->{
            if(destroyed||!mainFrame||view!=web||origin==null||
                !"https".equalsIgnoreCase(origin.getScheme())||
                !("chhachh.com".equalsIgnoreCase(origin.getHost())||"www.chhachh.com".equalsIgnoreCase(origin.getHost()))||
                (origin.getPort()!=-1&&origin.getPort()!=443))return;
            String raw;
            try{raw=msg.getData();}catch(RuntimeException e){return;}
            if(raw==null||raw.length()>8192)return;
            if("privacy".equals(raw)){showPrivacy();return;}
            receive(raw);
        });
        WebViewCompat.addDocumentStartJavaScript(web, """
            (() => {
              if(window!==window.top)return;
              const tx=window.ChhachhAdTransport;
              if(!tx||typeof tx.postMessage!=='function')return;
              let last=[];
              const full=(el,r)=>{
                if(r.width<180||r.height<180||r.left<0||r.top<0||
                    r.right>innerWidth+1||r.bottom>innerHeight+1)return false;
                for(const x of [r.left+4,(r.left+r.right)/2,r.right-4])
                  for(const y of [r.top+4,(r.top+r.bottom)/2,r.bottom-4]){
                    const hit=document.elementFromPoint(x,y);
                    if(!hit||!el.contains(hit))return false;
                  }
                return true;
              };
              function flush(){
                const result=[];
                if(!document.hidden)for(const s of last){
                  if(!s||typeof s.id!=='string'||!/^native-[a-z_]+-\\d+-\\d+$/.test(s.id))continue;
                  const el=document.querySelector('[data-chhachh-native-slot="'+s.id+'"]');
                  if(!el)continue;
                  const r=el.getBoundingClientRect();
                  if(full(el,r))result.push({id:s.id,area:s.area,x:r.left,y:r.top,w:r.width,h:r.height,vw:innerWidth,vh:innerHeight});
                }
                tx.postMessage(JSON.stringify(result));
              }
              Object.defineProperty(window,'ChhachhNativeAdsBridge',{value:Object.freeze({
                syncSlots(raw){let p;try{p=JSON.parse(raw)}catch(e){return}
                  if(!Array.isArray(p))return;last=p.slice(0,2);flush();}
              })});
              Object.defineProperty(window,'__chhachhNativeAdRefresh',{value:flush});
              let required=false,pending=false,observer=null;
              function renderPrivacy(){
                pending=false;
                const host=document.querySelector('.settings-legal-actions');
                const old=document.getElementById('mcNativeAdPrivacy');
                if(!required||!host){old?.remove();return;}
                if(old&&old.parentNode===host)return;
                old?.remove();
                const button=document.createElement('button');
                button.type='button';button.id='mcNativeAdPrivacy';button.className='btn smallbtn';
                button.textContent='Ad privacy choices';
                button.onclick=()=>tx.postMessage('privacy');
                host.append(button);
              }
              function schedule(){
                if(pending)return;pending=true;requestAnimationFrame(renderPrivacy);
              }
              Object.defineProperty(window,'__chhachhSetAdPrivacy',{value:(state)=>{
                required=!!state;
                if(required&&!observer){
                  observer=new MutationObserver(()=>{schedule();flush()});
                  const bind=()=>{const app=document.getElementById('app');
                    if(app&&required&&observer)observer.observe(app,{childList:true,subtree:true,attributes:true,attributeFilter:['hidden','aria-hidden','class']});};
                  if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',bind,{once:true});
                  else bind();
                }
                if(!required&&observer){observer.disconnect();observer=null;}
                schedule();
              }});
              document.addEventListener('visibilitychange',flush);
            })();
            """,origins);
        installed=true;
    }
    public void pageReady(){
        if(destroyed||!installed)return;
        documentReady=true;
        publishPrivacy();
        web.evaluateJavascript("window.__chhachhNativeAdRefresh?.()",null);
        apply();
    }
    public void resume(){active=true;if(documentReady)pageReady();}
    public void pause(){active=false;hideAll();}
    private boolean available(){return installed&&active&&documentReady&&!destroyed&&!activity.isFinishing()&&!activity.isDestroyed();}
    private void receive(String raw){
        List<Rect> next=new ArrayList<>();
        try{
            JSONArray array=new JSONArray(raw);
            Set<String> seen=new HashSet<>();
            for(int i=0;i<Math.min(array.length(),MAX_VISIBLE);i++){
                JSONObject o=array.optJSONObject(i);if(o==null)continue;
                Rect r=new Rect();
                r.id=o.optString("id","");r.area=o.optString("area","");
                r.x=(float)o.optDouble("x",-1);r.y=(float)o.optDouble("y",-1);
                r.w=(float)o.optDouble("w",0);r.h=(float)o.optDouble("h",0);
                r.vw=(float)o.optDouble("vw",0);r.vh=(float)o.optDouble("vh",0);
                if(!r.id.matches("native-[a-z_]+-[0-9]+-[0-9]+")||
                    !r.area.matches("[a-z_]{3,30}")||!r.id.startsWith("native-"+r.area+"-")||
                    !seen.add(r.id)||!Float.isFinite(r.x)||!Float.isFinite(r.y)||
                    !Float.isFinite(r.w)||!Float.isFinite(r.h)||!Float.isFinite(r.vw)||!Float.isFinite(r.vh)||
                    r.vw<180||r.vw>5000||r.vh<180||r.vh>5000||r.x<0||r.y<0||
                    r.w<180||r.h<180||r.h>1500||r.x+r.w>r.vw+1||r.y+r.h>r.vh+1)continue;
                next.add(r);
            }
        }catch(Exception error){return;}
        latest=next;apply();
    }
    private void startConsent(){
        if(consentStarted||!available()||latest.isEmpty())return;
        consentStarted=true;consentShowing=true;
        try{
            consent.requestConsentInfoUpdate(activity,new ConsentRequestParameters.Builder().build(),
                ()->{if(!destroyed){
                    publishPrivacy();
                    UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity,error->finishConsent());
                }},error->finishConsent());
        }catch(RuntimeException error){finishConsent();}
    }
    private void finishConsent(){
        if(destroyed)return;
        consentShowing=false;consentFinished=true;publishPrivacy();
        if(consent.canRequestAds()&&!sdkReady&&!initializing){
            initializing=true;
            try{MobileAds.initialize(activity,status->activity.runOnUiThread(()->{
                initializing=false;if(destroyed)return;sdkReady=true;apply();
            }));}catch(RuntimeException error){initializing=false;failVisible();}
        }else apply();
    }
    private void publishPrivacy(){
        if(!documentReady||destroyed)return;
        web.evaluateJavascript("window.__chhachhSetAdPrivacy?.("+
            (consent.getPrivacyOptionsRequirementStatus()==ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED)+")",null);
    }
    private void showPrivacy(){
        if(!available()||consentShowing||
            consent.getPrivacyOptionsRequirementStatus()!=ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED)return;
        consentShowing=true;hideAll();
        try{UserMessagingPlatform.showPrivacyOptionsForm(activity,error->{
            if(destroyed)return;clearSlots();finishConsent();
        });}catch(RuntimeException e){finishConsent();}
    }
    private void refreshConfig(){
        if(fetching||!available()||!consentFinished||!consent.canRequestAds())return;
        fetching=true;
        new Thread(()->{
            Map<String,String> next=new HashMap<>();
            boolean enabled=false,ok=false;
            HttpURLConnection c=null;
            try{
                c=(HttpURLConnection)new URL(CONFIG).openConnection();
                c.setInstanceFollowRedirects(false);c.setConnectTimeout(5000);c.setReadTimeout(5000);
                c.setRequestProperty("Accept","application/json");
                if(c.getResponseCode()==200)try(InputStream in=c.getInputStream()){
                    byte[] buf=new byte[32768];int n=0;
                    while(n<buf.length){int x=in.read(buf,n,buf.length-n);if(x<0)break;n+=x;}
                    if(n>0&&n<buf.length){
                        JSONObject d=new JSONObject(new String(buf,0,n,StandardCharsets.UTF_8)).optJSONObject("native_v2");
                        if(d!=null){
                            enabled=d.optBoolean("enabled",false);
                            JSONObject ids=d.optJSONObject("unit_ids"),places=d.optJSONObject("placements");
                            if(enabled&&ids!=null&&places!=null){
                                Iterator<String> keys=ids.keys();
                                while(keys.hasNext()){
                                    String k=keys.next(),unit=ids.optString(k,"");
                                    JSONObject place=places.optJSONObject(k);
                                    if(k.matches("[a-z_]{3,30}")&&place!=null&&place.optBoolean("enabled",false)&&
                                        unit.startsWith(PUBLISHER)&&unit.matches("ca-app-pub-[0-9]{16}/[0-9]{10}"))
                                        next.put(k,unit);
                                }
                            }
                            ok=true;
                        }
                    }
                }
            }catch(Exception ignored){}finally{if(c!=null)c.disconnect();}
            final boolean success=ok,allow=enabled;
            activity.runOnUiThread(()->{
                fetching=false;if(destroyed)return;
                if(!units.equals(next)||configEnabled!=(success&&allow))clearSlots();
                units.clear();units.putAll(next);configEnabled=success&&allow;
                configUntil=android.os.SystemClock.elapsedRealtime()+(success?120000L:30000L);
                apply();
            });
        },"ChhachhNativeAdConfig").start();
    }
    private void apply(){
        if(!available()||latest.isEmpty()||consentShowing){hideAll();return;}
        if(!consentStarted){hideAll();startConsent();return;}
        if(!consentFinished){hideAll();return;}
        if(!consent.canRequestAds()){clearSlots();failVisible();return;}
        if(!sdkReady){hideAll();return;}
        if(android.os.SystemClock.elapsedRealtime()>=configUntil){hideAll();refreshConfig();return;}
        if(!configEnabled){clearSlots();failVisible();return;}
        Set<String> visible=new HashSet<>();
        for(Rect r:latest)visible.add(r.id);
        for(Slot s:slots.values())if(s.view!=null&&!visible.contains(s.id))s.view.setVisibility(View.GONE);
        for(Rect r:new ArrayList<>(latest)){
            String unit=units.get(r.area);
            if(unit==null){notifyWeb(r.id,false);continue;}
            Slot s=slots.get(r.id);
            if(s!=null&&!unit.equals(s.unit)){destroySlot(r.id);s=null;}
            if(s==null){
                if(slots.size()>=MAX_CACHED)
                    for(String id:new ArrayList<>(slots.keySet()))if(!visible.contains(id)){destroySlot(id);break;}
                if(slots.size()>=MAX_CACHED)continue;
                s=new Slot(r.id,unit);slots.put(r.id,s);load(s);
            }else if(s.view!=null)place(s,r);
        }
    }
    private void load(Slot s){
        try{
            String unit=BuildConfig.DEBUG?TEST_ID:s.unit;
            new AdLoader.Builder(activity,unit).forNativeAd(ad->{
                if(destroyed||slots.get(s.id)!=s){ad.destroy();return;}
                s.ad=ad;s.view=buildView(ad);s.view.setVisibility(View.GONE);root.addView(s.view);
                notifyWeb(s.id,true);apply();
            }).withAdListener(new AdListener(){
                @Override public void onAdFailedToLoad(LoadAdError error){
                    if(destroyed||slots.get(s.id)!=s)return;
                    destroySlot(s.id);notifyWeb(s.id,false);
                }
            }).build().loadAd(new AdRequest.Builder().build());
        }catch(RuntimeException e){destroySlot(s.id);notifyWeb(s.id,false);}
    }
    private void place(Slot s,Rect r){
        if(web.getWidth()<=0||web.getHeight()<=0){s.view.setVisibility(View.GONE);return;}
        float scale=web.getWidth()/r.vw;
        int x=Math.round(r.x*scale),y=Math.round(r.y*scale),w=Math.round(r.w*scale),h=Math.round(r.h*scale);
        if(x<0||y<0||w<dp(180)||h<dp(180)||x+w>web.getWidth()+1||y+h>web.getHeight()+1){
            s.view.setVisibility(View.GONE);return;
        }
        int left=web.getLeft()-root.getPaddingLeft()+x,top=web.getTop()-root.getPaddingTop()+y;
        FrameLayout.LayoutParams old=s.view.getLayoutParams() instanceof FrameLayout.LayoutParams?
            (FrameLayout.LayoutParams)s.view.getLayoutParams():null;
        if(old==null||old.width!=w||old.height!=h||old.leftMargin!=left||old.topMargin!=top){
            FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(w,h,Gravity.TOP|Gravity.LEFT);
            lp.leftMargin=left;lp.topMargin=top;s.view.setLayoutParams(lp);
        }
        s.view.setVisibility(View.VISIBLE);
    }
    private int dp(float n){return Math.round(n*activity.getResources().getDisplayMetrics().density);}
    private GradientDrawable bg(int color,float radius){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;
    }
    private TextView label(String text,int size,int color,boolean bold){
        TextView t=new TextView(activity);t.setText(text);t.setTextSize(size);t.setTextColor(color);
        if(bold)t.setTypeface(null,Typeface.BOLD);return t;
    }
    private NativeAdView buildView(NativeAd ad){
        NativeAdView view=new NativeAdView(activity);view.setBackground(bg(Color.WHITE,14));
        LinearLayout col=new LinearLayout(activity);col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12),dp(8),dp(12),dp(10));
        view.addView(col,new FrameLayout.LayoutParams(-1,-1));
        TextView disclosure=label("Sponsored · Ad",11,0xff475569,true);
        col.addView(disclosure,new LinearLayout.LayoutParams(-1,dp(24)));
        LinearLayout row=new LinearLayout(activity);row.setGravity(Gravity.CENTER_VERTICAL);
        col.addView(row,new LinearLayout.LayoutParams(-1,dp(44)));
        ImageView icon=new ImageView(activity);icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams ilp=new LinearLayout.LayoutParams(dp(40),dp(40));ilp.rightMargin=dp(8);row.addView(icon,ilp);
        TextView headline=label(ad.getHeadline(),15,0xff111827,true);headline.setMaxLines(2);
        row.addView(headline,new LinearLayout.LayoutParams(0,-2,1));
        TextView body=label(ad.getBody(),12,0xff475569,false);body.setMaxLines(2);
        col.addView(body,new LinearLayout.LayoutParams(-1,dp(36)));
        MediaView media=new MediaView(activity);
        col.addView(media,new LinearLayout.LayoutParams(-1,0,1));
        TextView cta=label(ad.getCallToAction(),14,0xff083842,true);
        cta.setGravity(Gravity.CENTER);cta.setBackground(bg(0xff00f2ff,8));
        col.addView(cta,new LinearLayout.LayoutParams(-1,dp(40)));
        view.setHeadlineView(headline);view.setBodyView(body);view.setIconView(icon);
        view.setMediaView(media);view.setCallToActionView(cta);
        if(ad.getIcon()!=null)icon.setImageDrawable(ad.getIcon().getDrawable());else icon.setVisibility(View.GONE);
        if(ad.getBody()==null)body.setVisibility(View.GONE);
        if(ad.getCallToAction()==null)cta.setVisibility(View.GONE);
        if(ad.getMediaContent()!=null)media.setMediaContent(ad.getMediaContent());else media.setVisibility(View.GONE);
        view.setNativeAd(ad);return view;
    }
    private void notifyWeb(String id,boolean loaded){
        if(documentReady&&!destroyed)web.evaluateJavascript(
            "window.ChhachhNativeAds?."+(loaded?"loadedSlot":"failSlot")+"("+JSONObject.quote(id)+");",null);
    }
    private void failVisible(){for(Rect r:new ArrayList<>(latest))notifyWeb(r.id,false);}
    private void hideAll(){for(Slot s:slots.values())if(s.view!=null)s.view.setVisibility(View.GONE);}
    private void destroySlot(String id){
        Slot s=slots.remove(id);if(s==null)return;
        if(s.view!=null){root.removeView(s.view);s.view.destroy();}
        if(s.ad!=null)s.ad.destroy();
    }
    private void clearSlots(){for(String id:new ArrayList<>(slots.keySet()))destroySlot(id);}
    public void reset(){documentReady=false;latest.clear();clearSlots();}
    public void destroy(){destroyed=true;active=false;reset();units.clear();}
}

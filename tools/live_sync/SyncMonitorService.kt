package com.lomipe.devhub.core

import android.app.*
import android.content.*
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.*
import android.os.IBinder
import android.provider.Settings
import android.view.*
import android.widget.TextView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.media.AudioManager
import android.media.ToneGenerator
import kotlinx.coroutines.channels.Channel
import com.lomipe.devhub.data.Services
import com.lomipe.devhub.data.Prefs
import com.lomipe.devhub.ui.MainActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

data class SyncMonitorStatus(val running:Boolean=false,val message:String="")
class SyncMonitorService:Service(){
    companion object {
        val state=MutableStateFlow(SyncMonitorStatus())
        private const val CHANNEL="maxrepo_live_sync"
        private const val NOTIFICATION=10291
    }
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var job:Job?=null
    private var view:TextView?=null
    private var params:WindowManager.LayoutParams?=null
    private var window:WindowManager?=null
    private var lastMessage=""
    private var menu:ScrollView?=null
    private var menuStatus:TextView?=null
    private var menuDownload:Button?=null
    private var menuPause:Button?=null
    private var bindingLabel=""
    private var automatic=false
    private var sound=true
    private var working=false
    private var updatePending=false
    private val requests=Channel<Unit>(Channel.CONFLATED)
    private var chimeJob:Job?=null
    override fun onBind(intent:Intent?):IBinder?=null
    private fun notification(text:String):Notification{
        val launch=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop=PendingIntent.getService(this,1,Intent(this,SyncMonitorService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("MaxRepo Live Sync").setContentText(text).setOngoing(true)
            .setOnlyAlertOnce(true).setContentIntent(launch).addAction(Notification.Action.Builder(null,"Stop",stop).build()).build()
    }
    private fun report(message:String){
        if(lastMessage==message)return
        lastMessage=message
        state.value=SyncMonitorStatus(true,message)
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION,notification(message))
        view?.contentDescription="MaxRepo: "+message
        view?.text=if(working)"M…" else if(updatePending)"M!" else if(message.startsWith("Updated")||message.startsWith("Verified"))"M✓" else "M"
        menuStatus?.text=message
        menuDownload?.isEnabled=!working
        menuPause?.isEnabled=automatic
    }
    private fun showBubble(){
        if(!Settings.canDrawOverlays(this)||view!=null)return
        try{
            val wm=getSystemService(WINDOW_SERVICE) as WindowManager
            val size=(52*resources.displayMetrics.density).toInt()
            val lp=WindowManager.LayoutParams(size,size,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,PixelFormat.TRANSLUCENT).apply{gravity=Gravity.TOP or Gravity.START;x=16;y=200}
            val t=TextView(this).apply{
                text="M";textSize=20f;gravity=Gravity.CENTER;setTextColor(0xffffffff.toInt())
                background=GradientDrawable().apply{shape=GradientDrawable.OVAL;setColor(0xff2376d9.toInt())}
                contentDescription="Open MaxRepo"
            }
            var sx=0f;var sy=0f;var ox=0;var oy=0
            t.setOnTouchListener{_,event->
                when(event.actionMasked){
                    MotionEvent.ACTION_DOWN->{sx=event.rawX;sy=event.rawY;ox=lp.x;oy=lp.y;true}
                    MotionEvent.ACTION_MOVE->{lp.x=(ox+event.rawX-sx).toInt().coerceIn(0,(resources.displayMetrics.widthPixels-size).coerceAtLeast(0));lp.y=(oy+event.rawY-sy).toInt().coerceIn(0,(resources.displayMetrics.heightPixels-size).coerceAtLeast(0));runCatching{wm.updateViewLayout(t,lp)};true}
                    MotionEvent.ACTION_UP->{if(kotlin.math.abs(event.rawX-sx)+kotlin.math.abs(event.rawY-sy)<12*resources.displayMetrics.density)t.performClick();true}
                    else->true
                }
            }
            t.setOnClickListener{if(menu==null)showMenu() else closeMenu()}
            wm.addView(t,lp);window=wm;params=lp;view=t
        }catch(_:Exception){report("Floating bubble unavailable; monitoring via notification.")}
    }
    private fun closeMenu(){
        menu?.let{runCatching{window?.removeView(it)}}
        menu=null;menuStatus=null;menuDownload=null;menuPause=null
    }
    private fun showMenu(){
        val wm=window?:return
        if(menu!=null || !Settings.canDrawOverlays(this))return
        val density=resources.displayMetrics.density
        fun dp(n:Int)=(n*density).toInt()
        val panel=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            setPadding(dp(16),dp(12),dp(16),dp(12))
            background=GradientDrawable().apply{setColor(0xff202936.toInt());cornerRadius=dp(16).toFloat()}
        }
        fun label(value:String,size:Float)=TextView(this).apply{
            text=value;textSize=size;setTextColor(0xffeff5ff.toInt());setPadding(0,dp(4),0,dp(4));panel.addView(this)
        }
        fun action(value:String,click:()->Unit)=Button(this).apply{
            text=value;isAllCaps=false;setOnClickListener{click()};panel.addView(this,LinearLayout.LayoutParams(-1,-2))
        }
        label("MaxRepo — ZIP controls",20f)
        label(bindingLabel,13f)
        menuStatus=label(lastMessage.ifBlank{"Monitoring repository."},14f)
        label("Save and close Godot before overwriting. GitHub replaces matching files, including local edits. Backups are kept.",13f)
        menuDownload=action("Download full ZIP and overwrite"){
            // This first tap only opens explicit confirmation, bound to this session.
            if(!working){
                menuDownload?.text="Confirm overwrite — Godot is closed"
                menuDownload?.setOnClickListener{
                    if(!working){
                        working=true;closeMenu()
                        report("ZIP overwrite requested…")
                        requests.trySend(Unit)
                    }
                }
            }
        }.apply{isEnabled=!working}
        menuPause=action("Pause automatic overwrite"){
            automatic=false
            report("Automatic writes paused; still checking for changes.")
            menuPause?.isEnabled=false
        }.apply{isEnabled=automatic}
        action(if(sound)"Mute update chime" else "Enable update chime"){
            sound=!sound
            if(!sound)chimeJob?.cancel()
            closeMenu();showMenu()
        }
        action("Open MaxRepo"){closeMenu();startActivity(Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))}
        action("Close menu"){closeMenu()}
        action("Hide floating icon / stop"){closeMenu();stopSelf()}
        val scroll=ScrollView(this).apply{isFillViewport=false;addView(panel)}
        val width=minOf(dp(350),(resources.displayMetrics.widthPixels-dp(24)).coerceAtLeast(dp(180)))
        panel.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
        val height=minOf(panel.measuredHeight,(resources.displayMetrics.heightPixels-dp(48)).coerceAtLeast(dp(140)))
        val lp=WindowManager.LayoutParams(
            width,height,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,PixelFormat.TRANSLUCENT
        ).apply{gravity=Gravity.CENTER}
        try{wm.addView(scroll,lp);menu=scroll}catch(_:Exception){closeMenu();report("Floating menu unavailable; open MaxRepo.")}
    }
    private fun ding(){
        if(!sound||getSystemService(AudioManager::class.java).ringerMode!=AudioManager.RINGER_MODE_NORMAL)return
        chimeJob?.cancel()
        chimeJob=scope.launch{
            var generator:ToneGenerator?=null
            try{
                val g=ToneGenerator(AudioManager.STREAM_NOTIFICATION,55)
                generator=g
                g.startTone(ToneGenerator.TONE_PROP_BEEP,130)
                delay(220)
                g.startTone(ToneGenerator.TONE_PROP_BEEP,130)
                delay(170)
            }catch(ex:CancellationException){throw ex}catch(_:Exception){}
            finally{generator?.release()}
        }
    }
    private fun wifiConnected():Boolean{
        val cm=getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(intent?.action=="stop"){stopSelf();return START_NOT_STICKY}
        if(job?.isActive==true)return START_NOT_STICKY
        val account=intent?.getStringExtra("account")
        val repo=intent?.getStringExtra("repo")
        val branch=intent?.getStringExtra("branch")
        val folder=intent?.getStringExtra("folder")
        automatic=intent?.getBooleanExtra("approve",false)==true
        sound=intent?.getBooleanExtra("sound",true)==true
        val wifi=intent?.getBooleanExtra("wifi",false)==true
        val bubble=intent?.getBooleanExtra("bubble",false)==true
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL,"Project sync",NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTIFICATION,notification("Starting project monitor"))
        state.value=SyncMonitorStatus(true,"Starting project monitor")
        if(account==null||repo==null||branch==null||folder==null){lastMessage="Missing project binding.";stopSelf();return START_NOT_STICKY}
        bindingLabel=repo+" / "+branch+"\nFolder: "+Uri.parse(folder).lastPathSegment.orEmpty()
        if(bubble)showBubble()
        job=scope.launch{
            try{
                val api=Services.api(applicationContext,account)?:error("GitHub login unavailable.")
                val uri=Uri.parse(folder)
                val engine=SyncEngine(applicationContext,account,uri,repo,branch,api.http)
                var seen:String?=null
                var manual=false
                while(isActive){
                    check(Prefs(applicationContext).activeLogin==account){"Account changed. Restart monitoring from MaxRepo."}
                    try{
                        if(wifi&&!wifiConnected()){
                            if(manual){working=false;manual=false}
                            report("Waiting for Wi-Fi. Request overwrite again when connected.")
                        }else{
                            val head=engine.head()
                            val first=seen==null
                            val changed=!first && seen!=head
                            if(changed){updatePending=true;ding()}
                            seen=head
                            if(manual || (automatic && (first||changed))){
                                working=true
                                report("Checking ZIP snapshot "+head.take(8)+"…")
                                require(!engine.needsRecovery()){"Previous update requires recovery review. Stop monitoring and open MaxRepo."}
                                val preview=engine.preview()
                                check(Prefs(applicationContext).activeLogin==account){"Account changed."}
                                if(wifi)require(wifiConnected()){"Wi-Fi disconnected."}
                                val count=engine.applyAutomatic(preview){stage->report(stage)}
                                seen=preview.remote.head
                                updatePending=false;working=false
                                report(if(count==0)"Verified "+preview.remote.head.take(8)+" — local files match GitHub." else "Updated "+count+" files from ZIP "+preview.remote.head.take(8)+"; reopen Godot.")
                            }else if(changed||first){
                                updatePending=true
                                report("Update available — "+head.take(8)+". Tap bubble to download ZIP.")
                            }
                        }
                    }catch(ex:CancellationException){throw ex}catch(ex:Exception){
                        working=false;automatic=false;updatePending=true
                        report("Failed at ["+lastMessage+"]: "+Redactor.redact(ex.message?:ex.javaClass.simpleName)+". Stop monitoring to review recovery in MaxRepo.")
                        // No tight retry loop on network / API errors.
                        manual=false
                        delay(15000)
                    }
                    manual=withTimeoutOrNull(5000){requests.receive();true}?:false
                }
            }catch(ex:CancellationException){throw ex}
            catch(ex:Exception){lastMessage="Monitoring paused: "+Redactor.redact(ex.message?:ex.javaClass.simpleName)}
            finally{stopSelf()}
        }
        return START_NOT_STICKY
    }
    override fun onTimeout(startId:Int,fgsType:Int){lastMessage="Android monitoring time limit reached.";stopSelf()}
    override fun onDestroy(){
        scope.cancel()
        closeMenu()
        requests.close()
        view?.let{runCatching{window?.removeView(it)}}
        view=null;params=null;window=null
        stopForeground(STOP_FOREGROUND_REMOVE)
        state.value=SyncMonitorStatus(false,if(lastMessage.startsWith("Monitoring paused")||lastMessage.startsWith("Failed at")||lastMessage.contains("time limit"))lastMessage else "Monitoring stopped.")
        super.onDestroy()
    }
}

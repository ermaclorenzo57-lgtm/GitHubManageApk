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
        view?.text=if(message.startsWith("Update available"))"M!" else if(message.startsWith("Updated")||message.startsWith("Verified"))"M✓" else "M"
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
            t.setOnClickListener{startActivity(Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))}
            wm.addView(t,lp);window=wm;params=lp;view=t
        }catch(_:Exception){report("Floating bubble unavailable; monitoring via notification.")}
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
        val approve=intent?.getBooleanExtra("approve",false)==true
        val wifi=intent?.getBooleanExtra("wifi",false)==true
        val bubble=intent?.getBooleanExtra("bubble",false)==true
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL,"Project sync",NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTIFICATION,notification("Starting project monitor"))
        state.value=SyncMonitorStatus(true,"Starting project monitor")
        if(account==null||repo==null||branch==null||folder==null){lastMessage="Missing project binding.";stopSelf();return START_NOT_STICKY}
        if(bubble)showBubble()
        job=scope.launch{
            try{
                val api=Services.api(applicationContext,account)?:error("GitHub login unavailable.")
                val uri=Uri.parse(folder)
                val engine=SyncEngine(applicationContext,account,uri,repo,branch,api.http)
                var seen:String?=null
                while(isActive){
                    check(Prefs(applicationContext).activeLogin==account){"Account changed. Restart monitoring from MaxRepo."}
                    if(wifi&&!wifiConnected()){report("Waiting for Wi-Fi.");delay(5000);continue}
                    val head=engine.head()
                    if(head!=seen){
                        if(approve){
                            report("Checking ZIP snapshot "+head.take(8)+"…")
                            require(!engine.needsRecovery()){"Previous update requires recovery review."}
                            val preview=engine.preview()
                            require(preview.remote.head==head){"Branch changed while preparing. Restart monitor."}
                            check(Prefs(applicationContext).activeLogin==account){"Account changed."}
                            if(wifi&&!wifiConnected()){report("Waiting for Wi-Fi.");delay(5000);continue}
                            val count=engine.applyAutomatic(preview)
                            report(if(count==0)"Verified "+head.take(8)+" — local files match GitHub." else "Updated "+count+" files from ZIP "+head.take(8)+"; reopen Godot.")
                        }else{
                            // First check reports an available snapshot; subsequent checks report new commits.
                            report("Update available — open MaxRepo to review.")
                        }
                        seen=head
                    }
                    delay(5000)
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
        view?.let{runCatching{window?.removeView(it)}}
        view=null;params=null;window=null
        stopForeground(STOP_FOREGROUND_REMOVE)
        state.value=SyncMonitorStatus(false,if(lastMessage.startsWith("Monitoring paused")||lastMessage.contains("time limit"))lastMessage else "Monitoring stopped.")
        super.onDestroy()
    }
}

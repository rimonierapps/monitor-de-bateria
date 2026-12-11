package br.com.rimonier.monitorbateria

import android.app.*
import android.app.job.*
import android.content.*
import android.graphics.*
import android.os.*
import android.view.*
import android.widget.*
import java.io.File
import java.time.*
import java.time.format.DateTimeFormatter
import org.json.*

data class Sample(val time:Long,val level:Int,val plugged:Boolean,val screen:Boolean?)
object Store {
 fun samples(c:Context):List<Sample> {
  val f=File(c.filesDir,"samples.json")
  return try { val a=JSONArray(f.readText()); (0 until a.length()).map { val o=a.getJSONObject(it); Sample(o.getLong("t"),o.getInt("l"),o.getBoolean("p"),if(o.isNull("s")) null else o.getBoolean("s")) } } catch(e:Exception){emptyList()}
 }
 @Synchronized fun collect(c:Context,withNative:Boolean=true):String {
  val b=c.registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))
  val now=System.currentTimeMillis()
  val screenOn=try{c.getSystemService(PowerManager::class.java).isInteractive}catch(e:Exception){null}
  val live=Sample(now,b?.getIntExtra("level",-1)?:-1,(b?.getIntExtra("plugged",0)?:0)!=0,screenOn)
  val old=samples(c)
  val recovered=mutableListOf<Sample>()
  var error=""
  if(withNative) try {
   val p=ProcessBuilder("/system/bin/dumpsys","batterystats","--history").redirectErrorStream(true).start()
   val raw=p.inputStream.bufferedReader().use{it.readText()}
   p.waitFor()
   File(c.filesDir,"diagnostic.txt").writeText(raw)
   if(raw.contains("Permission Denial")||raw.contains("SecurityException")) throw Exception("sem permissão DUMP. Com ADB: adb shell pm grant br.com.rimonier.monitorbateria android.permission.DUMP")
   // BatteryStats history uses relative durations and explicit TIME/RESET anchors.
   val duration=Regex("([+-])?(?:(\\d+)d)?(?:(\\d+)h)?(?:(\\d+)m)?(?:(\\d+)s)?(?:(\\d+)ms)?")
   val entry=Regex("^\\s*([+-]?(?:\\d+[dhms])+\\d*(?:ms)?)\\s+(.*)$")
   val anchor=Regex("(?:TIME|RESET:TIME):\\s*(\\d{4}-\\d{2}-\\d{2}-\\d{2}-\\d{2}-\\d{2})")
   val fmt=DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss")
   var base:Long?=null; var level:Int?=null; var plugged=false; var screen:Boolean?=null
   for(line in raw.lines()){
    val m=entry.find(line)?:continue
    val d=duration.matchEntire(m.groupValues[1])?:continue
    val v=d.groupValues
    val delta=(if(v[1]=="-") -1 else 1)*( (v[2].toLongOrNull()?:0)*86400000+(v[3].toLongOrNull()?:0)*3600000+(v[4].toLongOrNull()?:0)*60000+(v[5].toLongOrNull()?:0)*1000+(v[6].toLongOrNull()?:0))
    val body=m.groupValues[2]
    anchor.find(body)?.let { base=LocalDateTime.parse(it.groupValues[1],fmt).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()-delta }
    if(body.contains("RESET")) {level=null;screen=null}
    Regex("(?:^|\\s)(\\d{3})(?:\\s|$)").find(body)?.groupValues?.get(1)?.toIntOrNull()?.takeIf{it in 0..100}?.let{level=it}
    if(Regex("(^|\\s)\\+plugged(\\s|$)").containsMatchIn(body)) plugged=true
    if(Regex("(^|\\s)-plugged(\\s|$)").containsMatchIn(body)) plugged=false
    if(Regex("(^|\\s)\\+screen(\\s|$)").containsMatchIn(body)) screen=true
    if(Regex("(^|\\s)-screen(\\s|$)").containsMatchIn(body)) screen=false
    val t=base?.plus(delta); val l=level
    if(t!=null&&l!=null&&t<=now&&t>now-90L*86400000) recovered.add(Sample(t,l,plugged,screen))
   }
   if(recovered.isEmpty()) error="Histórico nativo indisponível ou formato não reconhecido. Consulte o diagnóstico."
  } catch(e:Exception){error="Histórico nativo: "+e.message}
  val limit=now-90L*86400000
  val all=(old+recovered+listOf(live)).filter{it.level in 0..100&&it.time>=limit}.associateBy{it.time}.values.sortedBy{it.time}
  val a=JSONArray(); all.forEach{a.put(JSONObject().put("t",it.time).put("l",it.level).put("p",it.plugged).put("s",it.screen?:JSONObject.NULL))}
  val f=File(c.filesDir,"samples.json"); val tmp=File(c.filesDir,"samples.tmp"); tmp.writeText(a.toString()); if(!tmp.renameTo(f)) f.writeText(a.toString())
  if(!withNative) return "Coleta automática"
  return if(error.isEmpty()) "Histórico nativo: ${recovered.size} registros" else error+"\nColeta automática ativa: um registro a cada ~15 min a partir de agora."
 }
 fun boundary(day:LocalDate)=day.atTime(5,0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
 fun today():LocalDate {val n=LocalDateTime.now();return if(n.hour<5)n.toLocalDate().minusDays(1) else n.toLocalDate()}
 fun schedulePeriodic(c:Context){
  val js=c.getSystemService(JobScheduler::class.java)
  if(js.getPendingJob(25)!=null) return
  js.schedule(JobInfo.Builder(25,ComponentName(c,SampleJob::class.java)).setPeriodic(15*60*1000L).setPersisted(true).build())
 }
 fun schedule(c:Context){
  val a=c.getSystemService(AlarmManager::class.java)
  val pi=PendingIntent.getBroadcast(c,24,Intent(c,DailyReceiver::class.java),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
  val t=boundary(today().plusDays(1))
  if(Build.VERSION.SDK_INT<31||a.canScheduleExactAlarms()) a.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,t,pi) else a.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,t,pi)
 }
}
class DailyReceiver:BroadcastReceiver(){
 override fun onReceive(c:Context,i:Intent){val pending=goAsync(); Thread{try{Store.collect(c);Store.schedule(c);Store.schedulePeriodic(c)}finally{pending.finish()}}.start()}
}
class SampleJob:JobService(){
 override fun onStartJob(p:JobParameters):Boolean{Thread{try{Store.collect(this,false)}finally{jobFinished(p,false)}}.start();return true}
 override fun onStopJob(p:JobParameters)=true
}
class MainActivity:Activity(){
 private var date=Store.today()
 private var period=0
 private var status="Consultando histórico..."
 private var down=0f
 private var root:LinearLayout?=null
 private val bg=Color.rgb(17,22,28)
 override fun onCreate(b:Bundle?){super.onCreate(b);window.statusBarColor=bg;window.navigationBarColor=bg;render();refresh();Store.schedule(this);Store.schedulePeriodic(this)}
 private fun refresh(){Thread{val s=Store.collect(this);runOnUiThread{status=s;render()}}.start()}
 private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
 private fun text(s:String,size:Float=16f)=TextView(this).apply{text=s;textSize=size;setTextColor(Color.WHITE);setPadding(dp(8),dp(4),dp(8),dp(4))}
 private fun button(s:String,action:()->Unit)=Button(this).apply{text=s;setOnClickListener{action()};isAllCaps=false}
 private fun row()=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER}
 private fun render(){
  val r=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(12),dp(8),dp(12),dp(8));setBackgroundColor(bg)}
  root=r;setContentView(r)
  r.setOnApplyWindowInsetsListener{v,w->val t:Int;val bt:Int
   if(Build.VERSION.SDK_INT>=30){val i=w.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout());t=i.top;bt=i.bottom}else{t=w.systemWindowInsetTop;bt=w.systemWindowInsetBottom}
   v.setPadding(dp(12),t+dp(8),dp(12),bt+dp(8));w}
  r.requestApplyInsets()
  r.addView(text("Monitor de Bateria v2",22f))
  val tabs=row(); listOf("Diário","Semanal","Mensal").forEachIndexed{i,s->tabs.addView(button(s){period=i;render()},LinearLayout.LayoutParams(0,dp(44),1f))};r.addView(tabs)
  val nav=row();nav.addView(button("‹"){move(-1)});nav.addView(button(date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))){DatePickerDialog(this,{_,y,m,d->date=LocalDate.of(y,m+1,d).coerceAtMost(Store.today());render()},date.year,date.monthValue-1,date.dayOfMonth).show()},LinearLayout.LayoutParams(0,dp(48),1f));nav.addView(button("›"){move(1)});r.addView(nav)
  val start=when(period){1->date.minusDays(6);2->date.withDayOfMonth(1);else->date}
  val end=if(period==2)start.plusMonths(1) else date.plusDays(1)
  val from=Store.boundary(start);val to=Store.boundary(end)
  val all=Store.samples(this)
  val a=all.filter{it.time>=from&&it.time<to}
  val last=a.lastOrNull();val first=a.firstOrNull()
  val used=a.zipWithNext().filter{(x,y)->y.level<x.level}.sumOf{(x,y)->x.level-y.level}
  val charged=a.zipWithNext().filter{(x,y)->y.level>x.level}.sumOf{(x,y)->y.level-x.level}
  val screen=a.zipWithNext().filter{(x,y)->x.screen==true&&y.time-x.time<=6*3600000}.sumOf{(x,y)->y.time-x.time}
  val known=a.any{it.screen!=null}
  r.addView(text(last?.let{"${it.level}%  •  "+if(it.plugged)"Conectado" else "Descarregando"}?:"Sem registros",32f))
  r.addView(text("Ciclo: ${start.format(DateTimeFormatter.ofPattern("dd/MM"))} 05h – ${end.format(DateTimeFormatter.ofPattern("dd/MM"))} 05h",13f))
  r.addView(Graph(this,a,from,to),LinearLayout.LayoutParams(-1,0,1f))
  r.addView(text("Consumo observado: ${if(a.size>1)"$used%" else "—"}   |   Carga: ${if(a.size>1)"$charged%" else "—"}"))
  r.addView(text("Inicial: ${first?.level?.let{"$it%"}?:"—"}   |   Final: ${last?.level?.let{"$it%"}?:"—"}"))
  r.addView(text("Tela ligada: ${if(known)"${screen/3600000}h ${screen/60000%60}min (parcial)" else "indisponível"}",14f))
  r.addView(text(status,12f))
  val actions=row();actions.addView(button("Hoje"){date=Store.today();period=0;render()},LinearLayout.LayoutParams(0,dp(48),1f));actions.addView(button("Atualizar"){refresh()},LinearLayout.LayoutParams(0,dp(48),1f));actions.addView(button("CSV"){export(a)},LinearLayout.LayoutParams(0,dp(48),1f));actions.addView(button("Diag."){diag()},LinearLayout.LayoutParams(0,dp(48),1f));r.addView(actions)
 }
 private fun move(d:Int){date=(if(period==2)date.plusMonths(d.toLong()) else date.plusDays(d.toLong()*(if(period==1)7 else 1))).coerceAtMost(Store.today());render()}
 override fun dispatchTouchEvent(e:MotionEvent):Boolean{if(e.action==MotionEvent.ACTION_DOWN)down=e.x;if(e.action==MotionEvent.ACTION_UP&&kotlin.math.abs(e.x-down)>dp(100)){move(if(e.x>down)-1 else 1);return true};return super.dispatchTouchEvent(e)}
 private fun diag(){val f=File(filesDir,"diagnostic.txt");val t=if(f.exists())f.readText().take(60000) else "Sem diagnóstico ainda. Toque em Atualizar.";val i=Intent(Intent.ACTION_SEND).apply{type="text/plain";putExtra(Intent.EXTRA_TEXT,"Amostras: "+Store.samples(this@MainActivity).size+"\n"+t)};startActivity(Intent.createChooser(i,"Enviar diagnóstico"))}
 private fun export(a:List<Sample>){val csv="timestamp,nivel,conectado,tela\n"+a.joinToString("\n"){"${it.time},${it.level},${it.plugged},${it.screen?:""}"};val i=Intent(Intent.ACTION_SEND).apply{type="text/csv";putExtra(Intent.EXTRA_TEXT,csv)};startActivity(Intent.createChooser(i,"Exportar CSV"))}
}
class Graph(c:Context,val data:List<Sample>,val from:Long,val to:Long):View(c){
 private val p=Paint(3)
 override fun onDraw(canvas:Canvas){super.onDraw(canvas);val left=48f;val right=width-12f;val top=18f;val bottom=height-35f;if(bottom<=top)return
 p.textSize=12f*resources.displayMetrics.scaledDensity;p.strokeWidth=1f;p.color=0xff66717c.toInt()
 for(v in 0..100 step 25){val y=bottom-(bottom-top)*v/100;canvas.drawLine(left,y,right,y,p);canvas.drawText("$v%",0f,y,p)}
 p.color=0xff4ade80.toInt();p.strokeWidth=4f
 for((a,b) in data.zipWithNext()){if(b.time-a.time>6*3600000)continue;fun x(t:Long)=left+(right-left)*(t-from).toFloat()/(to-from).toFloat()
 fun y(l:Int)=bottom-(bottom-top)*l/100
 canvas.drawLine(x(a.time),y(a.level),x(b.time),y(b.level),p)}
 data.lastOrNull()?.let{p.color=0xff4ade80.toInt();canvas.drawCircle(left+(right-left)*(it.time-from).toFloat()/(to-from).toFloat(),bottom-(bottom-top)*it.level/100,8f,p)}
 p.color=0xff66717c.toInt();p.textSize=12f*resources.displayMetrics.scaledDensity;canvas.drawText("05h",left,bottom+25,p);canvas.drawText("05h",right-32,bottom+25,p)
 }
}

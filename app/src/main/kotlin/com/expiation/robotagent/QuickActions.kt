package com.expiation.robotagent

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.expiation.robotagent.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

internal data class RobotMapChoice(val id:String,val name:String)
internal data class MapChoices(val items:List<RobotMapChoice>,val current:String?,val mapping:Boolean=false)
/** One connected phone's routines on the robot's screen: [key] is its [PhoneRoutines] key, [label] "On <phone>". */
internal data class PhoneRoutineChoice(val key:String,val label:String,val items:List<DisinfectionTask>)
/**
 * Menu → Routines: [items] saved on this robot, then each connected phone's ([phones]), in their own
 * sections. A choice is a saved routine's id, or [choiceOf] for a phone's.
 */
internal data class RoutineChoices(val items:List<DisinfectionTask>,val phones:List<PhoneRoutineChoice> = emptyList()) {
 data class Pick(val phone:String?,val task:DisinfectionTask)
 val all:List<Pair<String,Pick>> get()=items.map {it.id to Pick(null,it)}+phones.flatMap {p->p.items.map {choiceOf(p.key,it.id) to Pick(p.key,it)}}
 fun pick(choice:String?):Pick? =choice?.let {c->all.firstOrNull {it.first==c}?.second}
 companion object {fun choiceOf(phone:String,id:String)="phone\u001F$phone\u001F$id"}
}

/**
 * Small one-shot requests to the navigation computer. Only the map pages ([MapStudio],
 * [PointsStudio]) poll it or decode its map image, and only while they are on screen.
 */
internal object RobotShortcuts {
 internal fun agent():AgentService=AgentHub.service ?: error("The robot agent is not running.")
 private fun address():String=agent().call {it.rosIp} ?: error("Waiting for the navigation connection. Try again shortly.")
 /** The web API for [MapWork]; [quick] gives up fast, for the 20-a-second speed stream. */
 internal fun nav(quick:Boolean=false):NavHttp=object:NavHttp {
  private val ip by lazy {address()} // once per use, not once per speed command
  override fun get(path:String)=request(ip,path,quick=quick)
  override fun post(path:String,body:String)=request(ip,path,body,quick=quick)
  override fun delete(path:String,body:String)=request(ip,path,body,"DELETE",quick)
 }
 internal fun work()=MapWork(nav())
 private fun request(ip:String,path:String,body:String?=null,method:String=if(body!=null) "POST" else "GET",quick:Boolean=false):String {
  val c=URL("http://$ip$path").openConnection() as HttpURLConnection
  if(quick) {c.connectTimeout=400;c.readTimeout=600} else {c.connectTimeout=1500;c.readTimeout=if(path==MapWork.SAVE_MAP) 20_000 else 4000}
  c.useCaches=false
  try {
   c.requestMethod=method
   if(body!=null) {val bytes=body.toByteArray();c.doOutput=true;c.setRequestProperty("Content-Type","application/json");c.setFixedLengthStreamingMode(bytes.size);c.outputStream.use {it.write(bytes)}}
   check(c.responseCode in 200..299) {"The navigation computer did not accept the request (${c.responseCode})."}
   val text=c.inputStream.use {input->
    val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
    while(true) {val count=input.read(buffer);if(count<0) break;check(out.size()+count<=8*1024*1024) {"The map list is too large to display here. Use the phone."};out.write(buffer,0,count)}
    out.toString("UTF-8")
   }
   val objectValue=Json.parseOrNull(text) as? Map<*,*>
   check(objectValue?.containsKey("error_code")!=true && objectValue?.containsKey("error")!=true) {"The robot refused the request. ${objectValue?.get("error") ?: ""}"}
   return text
  } catch(e:java.io.IOException) {
   throw IllegalStateException("Could not reach the navigation computer. Check the connection and try again.",e)
  } finally {c.disconnect()}
 }
 private fun obj(text:String):Map<*,*> =Json.parseOrNull(text) as? Map<*,*> ?: error("Unexpected reply from the navigation computer.")
 fun maps():MapChoices {
  val ip=address();val current=obj(request(ip,"/reeman/current_map"))["name"] as? String
  val raw=obj(request(ip,"/reeman/history_map"))["maps"] as? List<*> ?: emptyList<Any>()
  val choices=raw.mapNotNull {value->val m=value as? Map<*,*> ?: return@mapNotNull null
   val id=m["name"] as? String ?: return@mapNotNull null
   val alias=(m["alias"] as? String)?.takeIf {it.isNotBlank()} ?: ((m["map"] as? Map<*,*>)?.get("alias") as? String)?.takeIf {it.isNotBlank()}
   RobotMapChoice(id,alias ?: id)}.distinctBy {it.id}
  val mapping=runCatching {MapWork(nav()).mode()}.getOrNull().let {it==NavMode.MAPPING || it==NavMode.EXTENDING}
  return MapChoices(choices,current,mapping)
 }
 fun useMap(id:String) {
  val service=agent();val ip=address()
  val errors=service.call {it.beginLocalMapChange(SystemClock.elapsedRealtime())} ?: error("The robot is not responding.")
  check(errors.isEmpty()) {errors.joinToString("\n")}
  var confirmed=false
  try {
   request(ip,"/cmd/apply_map",Json.obj("name" to id))
   val current=obj(request(ip,"/reeman/current_map"))["name"] as? String
   check(current==id) {"The map change has not been confirmed. Refresh before continuing."}
   confirmed=true
  } finally {service.call {it.finishLocalMapChange(confirmed)}}
 }
 private fun manageMap(id:String, path:String, alias:String?=null) {
  val service=agent();val ip=address()
  val errors=service.call {it.beginLocalMapChange(SystemClock.elapsedRealtime())} ?: error("The robot is not responding.")
  check(errors.isEmpty()) {errors.joinToString("\n")}
  var confirmed=false
  try {
   if(path=="/cmd/trash_map") {
    val current=obj(request(ip,"/reeman/current_map"))["name"] as? String
    check(current!=null) {"Could not confirm the map in use. Refresh and try again."}
    check(current!=id) {"Switch to another map before deleting this map."}
   }
   val body=if(alias==null) Json.obj("name" to id) else Json.obj("name" to id,"alias" to alias)
   request(ip,path,body)
   confirmed=true
  } finally {service.call {it.finishLocalMapChange(confirmed,invalidatePoints=false)}}
 }
 fun renameMap(id:String,name:String) {
  val clean=name.trim()
  require(clean.isNotEmpty() && clean.length<=32) {"Use a map name between 1 and 32 characters."}
  manageMap(id,"/cmd/rename_map",clean)
 }
 fun deleteMap(id:String)=manageMap(id,"/cmd/trash_map")
 fun restoreMap(id:String)=manageMap(id,"/cmd/restore_map")
 fun deleteRoutine(id:String) {
  val deleted=agent().call {it.task.deleteRoutine(id)} ?: error("The robot is not responding.")
  check(deleted) {"This routine is running or has already been deleted. Refresh and try again."}
 }
 fun routines():RoutineChoices=agent().call {a->RoutineChoices(a.task.routines.toList(),a.task.phones.lists.map {PhoneRoutineChoice(it.key,it.label,it.routines)})} ?: error("The robot is not responding.")
 /** [phone]: the phone the routine is on ([PhoneRoutines] key); null: saved on the robot. Either runs the same way. */
 fun startRoutine(id:String,phone:String?=null):List<String> {
  val service=agent();val ip=address();val raw=obj(request(ip,"/reeman/position"))["waypoints"] as? List<*> ?: emptyList<Any>()
  var pile:String?=null
  val points=raw.mapNotNull {value->val point=value as? Map<*,*> ?: return@mapNotNull null;val name=point["name"] as? String ?: return@mapNotNull null
   if(name=="charging_pile" || (point["type"] as? String).orEmpty().contains("charg",ignoreCase=true)) pile=name
   val pose=point["pose"] as? Map<*,*>
   TaskPoint(name,(pose?.get("x") as? Number)?.toDouble(),(pose?.get("y") as? Number)?.toDouble())}
  return service.call {it.startLocalRoutine(id,points,pile,UUID.randomUUID().toString(),SystemClock.elapsedRealtime(),phone).reasons} ?: listOf("The robot is not responding.")
 }
 fun charge():List<String> = agent().call {it.requestLocalCharge(SystemClock.elapsedRealtime())} ?: listOf("The robot is not responding.")
}

internal enum class MapPage { NEW_MAP, POINTS }

@Composable internal fun QuickActionScreen(action:MenuAction,onDone:()->Unit) {
 var page by remember {mutableStateOf<MapPage?>(null)}
 var revision by remember {mutableIntStateOf(0)}
 when(page) {
  MapPage.NEW_MAP->{MapStudio(onBack={page=null;revision++},onPoints={page=MapPage.POINTS});return}
  MapPage.POINTS->{PointsStudio(onBack={page=null;revision++});return}
  null->key(revision) {QuickActionList(action,onDone,onPage={page=it})}
 }
}

@Composable private fun QuickActionList(action:MenuAction,onDone:()->Unit,onPage:(MapPage)->Unit) {
 val scope=rememberCoroutineScope()
 var maps by remember {mutableStateOf<MapChoices?>(null)}
 var routines by remember {mutableStateOf<RoutineChoices?>(null)}
 var selected by remember {mutableStateOf<String?>(null)}
 var loading by remember {mutableStateOf(true)}
 var busy by remember {mutableStateOf(false)}
 var notice by remember {mutableStateOf<String?>(null)}
 var trashedMap by remember {mutableStateOf<RobotMapChoice?>(null)}
 fun updateMap(operation:()->Unit, onSuccess:()->Unit={}) {scope.launch {
  busy=true;notice=null
  try {
   withContext(Dispatchers.IO) {operation()}
   onSuccess()
   maps=withContext(Dispatchers.IO) {RobotShortcuts.maps()}
   if(maps?.items?.none {it.id==selected}==true) selected=maps?.current
  } catch(cancelled:kotlinx.coroutines.CancellationException) {throw cancelled}
  catch(e:Exception) {notice=e.message ?: "Could not update maps. Refresh to check the robot."}
  finally {busy=false}
 }}
 fun load() {scope.launch {
  loading=true;notice=null
  try {withContext(Dispatchers.IO) {
   when(action) {MenuAction.MAPS->RobotShortcuts.maps();MenuAction.ROUTINES->RobotShortcuts.routines();else->RobotShortcuts.charge()}
  }.let {value->when(value) {
   is MapChoices->{maps=value;selected=value.current}
   is RoutineChoices->{routines=value;selected=value.all.firstOrNull()?.first}
   is List<*>->{if(value.isEmpty()) onDone() else notice=value.joinToString("\n")}
   else->Unit
  }} } catch(cancelled:kotlinx.coroutines.CancellationException) {throw cancelled}
  catch(e:Exception) {maps=null;routines=null;selected=null;notice=e.message ?: "Could not connect to the robot. Try again."}
  finally {loading=false}
 }}
 LaunchedEffect(action) {load()}
 if(androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!=null) BackHandler(onBack=onDone)
 QuickActionContent(action,maps,routines,selected,loading,busy,notice,onDone,onRefresh={load()},onSelect={selected=it},onConfirm={
  val id=selected ?: return@QuickActionContent
  scope.launch {
   busy=true;notice=null
   try {
    val errors=withContext(Dispatchers.IO) {if(action==MenuAction.MAPS) {RobotShortcuts.useMap(id);emptyList()}
     else routines?.pick(id)?.let {RobotShortcuts.startRoutine(it.task.id,it.phone)} ?: listOf("This routine is no longer listed. Refresh the list.")}
    if(errors.isEmpty()) onDone()
    else notice=errors.joinToString("\n")
   } catch(cancelled:kotlinx.coroutines.CancellationException) {throw cancelled}
   catch(e:Exception) {notice=e.message ?: "The robot could not complete the request."}
   finally {busy=false}
  }
 },onRenameMap={id,name->updateMap({RobotShortcuts.renameMap(id,name)})},
 onDeleteMap={map->updateMap({RobotShortcuts.deleteMap(map.id)},{trashedMap=map})},
 trashedMap=trashedMap,onRestoreMap={trashedMap?.let {map->updateMap({RobotShortcuts.restoreMap(map.id)},{trashedMap=null})}},
 onNewMap={onPage(MapPage.NEW_MAP)},onPoints={onPage(MapPage.POINTS)},
 onDelete={id->
  scope.launch {
   busy=true;notice=null
   try {
    withContext(Dispatchers.IO) {RobotShortcuts.deleteRoutine(id)}
    routines=withContext(Dispatchers.IO) {RobotShortcuts.routines()}
    if(selected==id) selected=routines?.all?.firstOrNull()?.first
   } catch(cancelled:kotlinx.coroutines.CancellationException) {throw cancelled}
   catch(e:Exception) {notice=e.message ?: "Could not delete the routine."}
   finally {busy=false}
  }
 })
}

@Composable internal fun QuickActionContent(action:MenuAction,maps:MapChoices?=null,routines:RoutineChoices?=null,selected:String?=null,
 loading:Boolean=false,busy:Boolean=false,notice:String?=null,onDone:()->Unit={},onRefresh:()->Unit={},onSelect:(String)->Unit={},onConfirm:()->Unit={},onDelete:(String)->Unit={},
 onRenameMap:(String,String)->Unit={_,_->},onDeleteMap:(RobotMapChoice)->Unit={},
 trashedMap:RobotMapChoice?=null,onRestoreMap:()->Unit={},onNewMap:()->Unit={},onPoints:()->Unit={}) {
 var confirm by remember {mutableStateOf(false)}
 var deleting by remember {mutableStateOf<DisinfectionTask?>(null)}
 var renamingMap by remember {mutableStateOf<RobotMapChoice?>(null)}
 var mapName by remember {mutableStateOf("")}
 var deletingMap by remember {mutableStateOf<RobotMapChoice?>(null)}
 val title=when(action) {MenuAction.MAPS->"Manage maps";MenuAction.ROUTINES->"Routines";else->"Go to charger"}
 Column(Modifier.fillMaxSize().background(ToolsColors.Background).padding(horizontal=40.dp,vertical=12.dp)) {
  SettingsHeading(title,"Back to robot",onDone)
  Spacer(Modifier.height(24.dp))
  if(action==MenuAction.CHARGER) {
   Text(if(loading) "Requesting return to charger…" else notice ?: "Request sent",color=ToolsColors.Muted,fontSize=22.sp)
   if(!loading) TextButton(onClick=onRefresh){Text("Try again",color=ToolsColors.Accent,fontSize=18.sp)}
  } else {
   val choices=if(action==MenuAction.MAPS) maps?.items?.map {it.id to it.name}.orEmpty() else routines?.all?.map {it.first to it.second.task.name}.orEmpty()
   Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
    Text(if(action==MenuAction.MAPS) "Saved on this robot" else "Choose a routine",color=ToolsColors.Muted,fontSize=18.sp,modifier=Modifier.weight(1f))
    TextButton(onClick=onRefresh,enabled=!loading && !busy){Text("Refresh",color=ToolsColors.Accent,fontSize=17.sp)}
   }
   if(action==MenuAction.MAPS && trashedMap!=null) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
    Text("Deleted ${trashedMap.name}",color=ToolsColors.Muted,fontSize=17.sp,modifier=Modifier.weight(1f))
    TextButton(onClick=onRestoreMap,enabled=!busy && !loading){Text("Undo delete",color=ToolsColors.Accent,fontSize=18.sp)}
   }
   if(action==MenuAction.MAPS && maps?.mapping==true) Row(Modifier.fillMaxWidth().padding(vertical=6.dp).background(ToolsColors.Panel,androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(start=18.dp,end=6.dp),verticalAlignment=Alignment.CenterVertically) {
    Text("A new map is being made",color=Color.White,fontSize=19.sp,modifier=Modifier.weight(1f))
    TextButton(onClick=onNewMap,enabled=!busy){Text("Continue",color=ToolsColors.Accent,fontSize=18.sp)}
   }
   notice?.let {Text(it,color=ToolsColors.Amber,fontSize=17.sp,modifier=Modifier.padding(vertical=8.dp))}
   if(loading) Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){CircularProgressIndicator(color=ToolsColors.Accent)}
   else if(choices.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
    Text(if(notice!=null) "List unavailable" else if(action==MenuAction.MAPS) "No saved maps found" else "No routines on this robot or a connected phone",color=Color.White,fontSize=24.sp)
   } else if(action==MenuAction.ROUTINES && routines!=null) LazyColumn(Modifier.weight(1f)) {
    // Two lists: the robot's own, then each connected phone's, under its name.
    item(key="h-saved") {RoutineSectionHeading("Saved on this robot")}
    if(routines.items.isEmpty()) item(key="e-saved") {Text("None saved on this robot yet",color=ToolsColors.Muted,fontSize=18.sp,modifier=Modifier.padding(vertical=14.dp))}
    items(routines.items,key={"s-"+it.id}) {r->RoutineRow(r.id,r,r.id==selected,busy || loading,onSelect,onDelete={deleting=r})}
    routines.phones.forEach {phone->
     item(key="h-"+phone.key) {RoutineSectionHeading(phone.label,"Until the phone disconnects")}
     if(phone.items.isEmpty()) item(key="e-"+phone.key) {Text("No routines on this phone",color=ToolsColors.Muted,fontSize=18.sp,modifier=Modifier.padding(vertical=14.dp))}
     items(phone.items,key={"p-"+phone.key+"-"+it.id}) {val c=RoutineChoices.choiceOf(phone.key,it.id);RoutineRow(c,it,c==selected,busy,onSelect)}
    }
   } else LazyColumn(Modifier.weight(1f)) {
    items(choices,key={it.first}) {(id,name)->
     Row(Modifier.fillMaxWidth().heightIn(min=70.dp).clickable(enabled=!busy){onSelect(id)},verticalAlignment=Alignment.CenterVertically) {
      RadioButton(selected=id==selected,onClick={onSelect(id)},enabled=!busy,colors=RadioButtonDefaults.colors(selectedColor=ToolsColors.Accent))
      Column(Modifier.weight(1f).padding(start=12.dp)) {
       Text(name,color=Color.White,fontSize=22.sp)
      }
      if(action==MenuAction.MAPS) {
       if(id==maps?.current) Text("In use",color=ToolsColors.Green,fontSize=16.sp)
       TextButton(onClick={renamingMap=RobotMapChoice(id,name);mapName=name},enabled=!busy && !loading) {
        Text("Rename",color=ToolsColors.Accent,fontSize=18.sp)
       }
       TextButton(onClick={deletingMap=RobotMapChoice(id,name)},enabled=!busy && !loading && maps?.current!=null && id!=maps.current) {
        Text("Delete",color=if(id==maps?.current) ToolsColors.Muted else ToolsColors.Amber,fontSize=18.sp)
       }
      }
     }
     HorizontalDivider(color=ToolsColors.Line)
    }
   }
   Row(Modifier.fillMaxWidth().padding(top=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
    if(action==MenuAction.MAPS) {
     // Making maps works with no phone: start one here, or edit the points on the map in use.
     QuietButton("New map",enabled=!loading && !busy && maps!=null,onClick=onNewMap)
     QuietButton("Disinfection points",enabled=!loading && !busy && maps?.current!=null && !maps.mapping,onClick=onPoints)
    }
    Spacer(Modifier.weight(1f))
    Button(onClick={confirm=true},shape=androidx.compose.foundation.shape.RoundedCornerShape(12.dp),enabled=selected!=null && !loading && !busy && (action!=MenuAction.MAPS || (selected!=maps?.current && maps?.mapping!=true)),
     colors=ButtonDefaults.buttonColors(containerColor=ToolsColors.Accent,contentColor=SignColors.Ink),modifier=Modifier.heightIn(min=52.dp)) {
     Text(if(busy) "Please wait…" else if(action==MenuAction.MAPS) "Use map" else "Start routine",fontSize=18.sp)
    }
   }
  }
 }
 renamingMap?.let {map->
  AlertDialog(onDismissRequest={renamingMap=null},title={Text("Rename map")},
   text={OutlinedTextField(value=mapName,onValueChange={mapName=it},singleLine=true,label={Text("Map name")},
    supportingText={Text("1–32 characters")},isError=mapName.trim().isEmpty() || mapName.trim().length>32)},
   confirmButton={TextButton(onClick={renamingMap=null;onRenameMap(map.id,mapName.trim())},
    enabled=!busy && mapName.trim().isNotEmpty() && mapName.trim().length<=32){Text("Save")}},
   dismissButton={TextButton(onClick={renamingMap=null}){Text("Cancel")}})
 }
 deletingMap?.let {map->
  AlertDialog(onDismissRequest={deletingMap=null},title={Text("Delete ${map.name}?")},
   text={Text("Move this saved map to the robot’s bin? You can undo the deletion here. The map in use cannot be deleted.")},
   confirmButton={TextButton(onClick={deletingMap=null;onDeleteMap(map)},enabled=!busy && map.id!=maps?.current){Text("Delete")}},
   dismissButton={TextButton(onClick={deletingMap=null}){Text("Cancel")}})
 }
 deleting?.let {routine->
  AlertDialog(onDismissRequest={deleting=null},title={Text("Delete ${routine.name}?")},
   text={Text("Remove this routine from the robot? A phone that has it deletes its copy too when it next connects. A running routine cannot be deleted.")},
   confirmButton={TextButton(onClick={deleting=null;onDelete(routine.id)},enabled=!busy){Text("Delete")}},
   dismissButton={TextButton(onClick={deleting=null}){Text("Cancel")}})
 }
 if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Text(if(action==MenuAction.MAPS) "Use this map?" else "Start this routine?")},
  text={Text(if(action==MenuAction.MAPS) "The robot assumes it is on this map's charger. Dock it there before a routine." else if(routines?.pick(selected)?.task?.lampsOff==true) "This is a route test. The robot will move between the saved stops with UV off." else "The robot will move between the saved stops and run the selected UV routine. Clear the area before starting.")},
  confirmButton={TextButton(onClick={confirm=false;onConfirm()}){Text(if(action==MenuAction.MAPS) "Use map" else "Start routine")}},dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}})
}

@Composable private fun RoutineSectionHeading(title:String,note:String?=null) {
 Row(Modifier.fillMaxWidth().padding(top=16.dp,bottom=6.dp),verticalAlignment=Alignment.Bottom) {
  Text(title,color=ToolsColors.Accent,fontSize=18.sp,modifier=Modifier.weight(1f))
  note?.let {Text(it,color=ToolsColors.Muted,fontSize=15.sp)}
 }
 HorizontalDivider(color=ToolsColors.Line)
}

/** [onDelete]: only for a routine saved on the robot; a phone's comes back from the phone, so it has none. */
@Composable private fun RoutineRow(choice:String,task:DisinfectionTask,selected:Boolean,busy:Boolean,onSelect:(String)->Unit,onDelete:(()->Unit)?=null) {
 Row(Modifier.fillMaxWidth().heightIn(min=70.dp).clickable(enabled=!busy){onSelect(choice)},verticalAlignment=Alignment.CenterVertically) {
  RadioButton(selected=selected,onClick={onSelect(choice)},enabled=!busy,colors=RadioButtonDefaults.colors(selectedColor=ToolsColors.Accent))
  Column(Modifier.weight(1f).padding(start=12.dp)) {
   Text(task.name,color=Color.White,fontSize=22.sp)
   Text("${task.stops.size} stops · ${task.rounds} "+if(task.rounds==1) "round" else "rounds",color=ToolsColors.Muted,fontSize=16.sp)
  }
  if(onDelete!=null) TextButton(onClick=onDelete,enabled=!busy) {Text("Delete",color=ToolsColors.Amber,fontSize=18.sp)}
 }
 HorizontalDivider(color=ToolsColors.Line)
}

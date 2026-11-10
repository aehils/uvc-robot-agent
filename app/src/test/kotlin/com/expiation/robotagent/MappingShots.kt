package com.expiation.robotagent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import app.cash.paparazzi.*
import com.android.resources.*
import com.expiation.robotagent.core.*
import org.junit.Rule
import org.junit.Test

/** On-robot mapping: the Maps entry points, the new-map steps, and the points page. */
class MappingShots {
 @get:Rule val paparazzi=Paparazzi(deviceConfig=DeviceConfig.NEXUS_7.copy(screenWidth=1024,screenHeight=600,xdpi=160,ydpi=160,density=Density.MEDIUM,orientation=ScreenOrientation.LANDSCAPE,softButtons=false),showSystemUi=false)
 private fun shot(id:String,body:@Composable ()->Unit) {paparazzi.snapshot(id) {MaterialTheme(colorScheme=darkColorScheme(primary=SignColors.CalmGreen,onPrimary=SignColors.Ink)){body()}}}
 @Composable private fun tools(body:@Composable ()->Unit) {Column(Modifier.fillMaxSize()){RobotStatusHeader(Samples.ready,{},{});Box(Modifier.weight(1f)){RobotToolsViewport{body()}}}}

 /** A ward drawn the way the robot sends its scan: grey unknown, white free space, black walls. */
 private val scan by lazy {Bitmap.createBitmap(400,300,Bitmap.Config.ARGB_8888).also {b->
  val c=Canvas(b);c.drawColor(0xFFCDCDCD.toInt())
  val free=Paint().apply {color=0xFFFFFFFF.toInt()};val wall=Paint().apply {color=0xFF000000.toInt();strokeWidth=4f;style=Paint.Style.STROKE}
  c.drawRect(40f,40f,220f,260f,free);c.drawRect(220f,120f,360f,200f,free);c.drawRect(260f,40f,360f,120f,free)
  c.drawRect(40f,40f,220f,260f,wall);c.drawRect(260f,40f,360f,120f,wall)
  c.drawLine(220f,120f,360f,120f,wall);c.drawLine(220f,200f,360f,200f,wall);c.drawLine(360f,120f,360f,200f,wall)
 }.asImageBitmap()}
 private val frame=NavPicture(400,300,0.05,0.0,0.0,"")
 private val pile=NavPoint("charging_pile","charge",NavPose(3.0,2.5,1.57))
 private val beds=listOf(NavPoint("Bed 1","delivery",NavPose(4.0,10.0,0.0)),NavPoint("Bed 2","delivery",NavPose(8.0,6.0,0.0)),NavPoint("Sluice room","delivery",NavPose(15.5,8.0,0.0)))
 private val live by lazy {MapView(scan,frame,NavPose(6.0,6.5,0.6))}

 @Test fun mappingScreens() {
  shot("MAP01"){tools {QuickActionContent(MenuAction.MAPS,maps=MapChoices(listOf(RobotMapChoice("ward-a","Ward A"),RobotMapChoice("ward-b","Ward B")),"ward-a"),selected="ward-a")}}
  shot("MAP02"){tools {QuickActionContent(MenuAction.MAPS,maps=MapChoices(listOf(RobotMapChoice("ward-a","Ward A")),"ward-a",mapping=true),selected="ward-a")}}
  shot("MAP03"){tools {MapStudioContent(MapStage.INTRO,docked=true)}}
  shot("MAP04"){tools {MapStudioContent(MapStage.INTRO,docked=false)}}
  shot("MAP05"){tools {MapStudioContent(MapStage.MAPPING,MapView(waiting="The map appears here as the robot drives."),DriveView(problem="On the charger.",docked=true),docked=true)}}
  shot("MAP06"){tools {MapStudioContent(MapStage.MAPPING,live,DriveView(held=Arrow.FORWARD))}}
  shot("MAP07"){tools {MapStudioContent(MapStage.MAPPING,live,DriveView(problem="Release the emergency stop."))}}
  shot("MAP08"){tools {MapStudioContent(MapStage.SAVED,saved=SavedNewMap("new","Ward C",true))}}
  shot("MAP09"){tools {PointsStudioContent("Ward C",live.copy(pose=NavPose(3.0,2.5,1.57)),DriveView(problem="On the charger.",docked=true),
   NavPoints(emptyList(),null),docked=true)}}
  shot("MAP10"){tools {PointsStudioContent("Ward C",live.copy(points=beds,pile=pile,selected="Bed 2"),DriveView(),NavPoints(beds,pile),selected="Bed 2")}}
 }
}

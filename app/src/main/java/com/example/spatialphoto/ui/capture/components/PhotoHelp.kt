package com.example.spatialphoto.ui.capture.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.*
import com.pico.spatial.ui.design.icons.PicoIcons
import com.pico.spatial.ui.design.icons.outlined.ArrowLeft
import com.example.spatialphoto.BuildConfig

@Composable internal fun PhotoHelp(onClose:()->Unit,onCapture:()->Unit) {
    Column(Modifier.fillMaxSize()) {
        TitleBar(titleAlignment=TitleAlignment.Center,title={Text("使用帮助")},
            leadingActions={
                IconButton(onClick=onClose,modifier=Modifier.size(48.dp),size=IconButtonDefaults.iconButtonSize(48.dp)) {
                    Icon(PicoIcons.Outlined.ArrowLeft,"返回相册",Modifier.size(24.dp))
                }
            })
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=40.dp),
            verticalArrangement=Arrangement.spacedBy(22.dp)) {
            HelpItem("怎样拍出层次感",
                "试着把近处的花盆和远处的窗户一起拍进画面。光线充足、物体静止时，轮廓更清楚。玻璃、镜面和移动中的人物容易出现缺口或变形。")
            HelpItem("拍完可以继续做什么",
                "每张照片通常约 1～2 分钟可以查看立体效果。期间可以继续拍照，也可以浏览照片库。连拍的照片会按顺序完成，你可以在相册里查看进度。第一次重建可能要多等一会儿。")
            HelpItem("怎样看立体效果",
                "打开内置空间照片或已完成的照片，轻轻左右移动头部，看看近处的物体怎样掠过远处的背景。移动幅度太大时，边缘可能露出空隙。点「返回 2D 照片」可以对照原图。")
            HelpItem("回到现场",
                "取景页提示能记住位置后再拍照。打开重建好的照片，点「回到现场」，对照原图环顾四周。按提示移动、转头，对齐后画面会固定在原处。点「看现在」透过取景框看现实，点「看当时」恢复照片。侧看可能有空隙，移动前请先看清周围。内置照片和没有位置记录的照片可在窗口查看。")
            HelpItem("分享动图",
                "在空间照片下方点「分享动图」，也可以从照片右上角的「…」打开。预览左右摆动的效果后，点「分享」选择应用，或点「存到相册」保存 GIF。对方用普通屏幕就能看。")
            HelpItem("保存和导出",
                "照片只保存在头显里。卸载前，点「全部导出」保存原图和已完成的空间照片。首次导出时选择保存位置，之后到该位置的 SpatialPhoto 文件夹查找。重复导出会跳过已有文件。")
            HelpItem("遇到问题",
                "重建失败时，点开照片可以查看原因并重试。立体效果打不开时，可以重试加载或先看原图。反馈时请附上提示文字、操作步骤和应用版本 ${BuildConfig.VERSION_NAME}。")
            Spacer(Modifier.height(4.dp))
        }
        Row(Modifier.fillMaxWidth().padding(32.dp),horizontalArrangement=Arrangement.spacedBy(16.dp)) {
            Button(onClick=onClose,modifier=Modifier.weight(1f)){Text("进入相册")}
            Button(onClick=onCapture,modifier=Modifier.weight(1f)){Text("开始拍摄")}
        }
    }
}

@Composable private fun HelpItem(title:String,body:String) {
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(title,style=PicoTheme.typography.titleSmall,color=PicoTheme.colorScheme.labelPrimary)
        Text(body,style=PicoTheme.typography.bodyMedium,color=PicoTheme.colorScheme.labelSecondary)
    }
}

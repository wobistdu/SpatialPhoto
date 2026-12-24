# 空间拍照

PICO 头显上的单图空间重建研究应用。在 Fullspace 取景拍照，在普通窗口查看原图或小角度移动头部观察空间照片。后台逐张重建，可继续拍摄、浏览及导出原图与 PLY。

## V0.8.1 现场对齐校正

- 选择「回到现场」，按提示站好后，可以点回放面板上的「对齐校正」对比同一张照片的两种摆放。每次进入默认开启，关闭会恢复 V0.8.0 的投影。点「看现在」时边框会随校正同步变化。
- 回放边缘逐渐透出实景，减少转头时边缘闪动和拉伸。校正参数来自 Swan 实拍验证，实际贴合程度会随拍摄距离和场景变化。离拍摄点较远时，遮挡物背后仍可能出现空隙。
- 校正只影响本次现场回放，已有原图、点云和位置记录保持不变。普通窗口查看、重建、导出和分享沿用原有流程。

## V0.8.0 回到现场

- 拍摄时等取景页提示可以记住位置。重建完成后，在原来的房间打开照片，选择「回到现场」。对照原图环顾四周，再按方向和距离提示移动或转头。请先确认周围有足够的活动空间。
- 对齐后，照片固定在拍摄时的位置。「看现在」隐藏空间照片，保留边框和操作按钮。「看当时」恢复照片。大角度侧看可能露出空隙。
- 位置记录和空间锚点仅供本机回放，导出原图、PLY 或分享动图均不包含锚点。设备暂时无法定位时仍能拍照。没有位置记录的照片、旧照片和内置示例均可在原来的窗口查看。
- 继续使用 1024 模型和最多 33 万个框内高斯点。升级沿用原相册，不会为旧照片补写位置或重复重建。

## 0.7 体验

- 新照片会按画面纹理分配细节点。先排除遮挡边界，再用原图和半尺寸图一起校正颜色，让窗格、织物等细节在不同大小的窗口中都能看清。保留原来的 1024 模型和 33 万点上限。升级不会重新生成或覆盖已拍照片。
- 从照片卡片右上角的「…」、2D 照片右上角的分享按钮或 3D 浏览下方的「分享动图」打开预览。点「分享」后自行选择接收应用，或点「存到相册」保存到 `Pictures/SpatialPhoto`。旧空间照片和内置图也可使用。
- 在头显本地从 3D 场景渲染 25 个左右小角度视图，生成长边 640 像素、48 帧、约 2.9 秒的循环 GIF。系统分享仅授予 GIF 的临时读取权限。接收方不需要头显。大幅遮挡、玻璃及镜面仍可能出现空隙或变形。

## 致谢与许可

本项目使用 Apple 研究项目 [SHARP](https://github.com/apple-aiml-research/ml-sharp) 的模型及权重，感谢 SHARP 作者的研究工作。相关论文为 [Sharp Monocular View Synthesis in Less Than a Second](https://arxiv.org/abs/2512.10685)。

随附模型是 SHARP 的 1024 FP16 研究衍生版本，针对 PICO B3110 分为 8 个预编译 NPU 段和 8 个 CPU 段。变更记录见 [模型来源说明](app/src/main/assets/models/NOTICE.txt)。

Apple Machine Learning Research Model is licensed under the Apple Machine Learning Research Model License Agreement. 完整条款见 [Apple 模型许可](app/src/main/assets/models/LICENSE_MODEL)。模型及其衍生版本仅供许可规定的非商业科学研究和学术活动，许可排除商业利用和产品开发。Apple 的 [SHARP 代码许可](https://github.com/apple-aiml-research/ml-sharp/blob/main/LICENSE) 和 [第三方致谢](https://github.com/apple-aiml-research/ml-sharp/blob/main/ACKNOWLEDGEMENTS) 可在上游查看。

本应用使用 [ONNX Runtime](https://github.com/microsoft/onnxruntime)、PICO Spatial SDK 和 AndroidX 等依赖，各组件适用各自的许可和分发条款。应用自身代码目前未声明独立开源许可，公开访问本仓库不构成对该代码的额外授权。

## 构建

需要 JDK 17 或以上、Android SDK 35、NDK 27.2.12479018、CMake 3.22.1。配置 ANDROID_HOME 或在 local.properties 中指定 sdk.dir。从工程根运行：

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

默认构建 VibeLab 应用 `com.example.spatialphoto`，版本 V0.8.1（81）。正式版沿用原应用私有相册，升级需使用一致的签名。如需与商店版并存的独立体验包，使用 `./gradlew -PspatialPhotoPreview=true :app:assembleDebug`。体验包的照片库与正式版分开。

可用以下命令在本机运行合成场景回归测试，覆盖点数、遮挡边界、颜色拟合、旧版兼容性和现场回放边缘渐隐。

```sh
cpp=app/src/main/cpp
c++ -std=c++17 -O2 -pthread -I"$cpp" app/src/test/cpp/reconstruction_test.cpp \
    "$cpp/photo_refine.cpp" "$cpp/surface_detail.cpp" -o /tmp/spatialphoto-reconstruction-test
/tmp/spatialphoto-reconstruction-test
c++ -std=c++17 -O2 -I"$cpp" app/src/test/cpp/replay_edge_test.cpp -o /tmp/spatialphoto-replay-edge-test
/tmp/spatialphoto-replay-edge-test
```

## 模型与资产

新拍照片统一进行 1024 重建，经过原图颜色拟合、自适应合并和裁边后最多保留 330,000 个高斯点。两张内置场景可直接预览。构建时 Gradle 校验并合并 model-weights 中的分片，从 Maven Central 的 Qualcomm AAR 提取运行库，按 hd-index.json 校验每个运行时文件。相机和重建均在头显本地运行。

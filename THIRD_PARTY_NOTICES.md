# 第三方声明

[MIT](LICENSE) 适用于本项目原创代码。以下材料保留各自的版权与许可。

| 材料 | 使用位置和来源 | 随附说明 |
| --- | --- | --- |
| Noto Sans SC | Android 内置中文字体，来自 [Google Fonts](https://github.com/google/fonts/tree/main/ofl/notosanssc) | [SIL Open Font License 1.1](LICENSES/Noto-Sans-SC-OFL.txt) |
| Gradle Wrapper 8.11.1 | [Gradle](https://github.com/gradle/gradle/tree/v8.11.1) 构建入口与包装器 | [License](LICENSES/Gradle-LICENSE.txt) · [Notice](LICENSES/Gradle-NOTICE.txt) |
| Stringers | Compose 控件的设计与动效参考，包括数字滚动、卡片、语音和图表交互。参考 [Stringers 开源项目](https://github.com/komako-workshop/stringers) 和 [动效示例](https://stringers.io/motion) | [上游项目 MIT 声明](LICENSES/Stringers-MIT.txt) |

Android 采用 Kotlin、Compose、Room 等组件，网页采用 Vue、ECharts 和 Lucide 等依赖，服务使用 FastAPI 和 SQLite。各运行依赖的版本见 [Android 依赖清单](gradle/libs.versions.toml)、[Web 锁文件](web/package-lock.json) 与 [服务依赖](backend/requirements.txt)。依赖由各自的包管理器安装。重新分发构建产物时，请核对实际包含的组件和许可。

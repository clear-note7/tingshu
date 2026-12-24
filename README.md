# 声纸 · VoxPage (Android v1.0.01)

纯离线安卓应用（无联网权限），支持 **TXT / PDF 转语音导出 WAV** 以及 **实时语音/音频转文字导出 TXT / PDF**。

## 覆盖安装机制说明
- 固定包名：`com.voxpage.shengzhi`
- 固定签名文件：`keystore/shengzhi-release.jks`
- 证书 SHA-256：`93:17:28:61:84:2F:92:CD:8B:84:83:94:52:CB:7D:71:B7:0C:AA:36:92:E1:81:FF:84:F1:26:85:8F:6D:8F:3F`
- 起始版本：`versionName = "1.0.01"`，`versionCode = 10001`

后续发布 `1.0.02`、`1.0.03` 时，保持 `keystore/shengzhi-release.jks` 和 `applicationId` 不变，递增 `versionCode`（`10002`、`10003`）与 `versionName`，手机安装新包即可直接**覆盖安装**，保留原有数据，无需卸载旧版。

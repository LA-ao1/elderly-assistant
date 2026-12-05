# 003 双角色路由 + Launcher 动态启停

**Blocked by**: 001
**主责**: B
**Spec**: §3.1.1、§1.3 红线 4

## 目标
同一个 APK 装到两台手机：选"我是长辈"的那台接管桌面，选"我是家人"的那台按 Home 键绝不弹出桌面选择框。

## 涉及层
- [ ] 数据层：`EncryptedSharedPreferences` 持久化 `role`（ELDER/FAMILY）与 `device_uuid`（UUID v4）
- [ ] 逻辑层：`LauncherActivity` 在 manifest 中 `android:enabled="false"`；选长辈后 `setComponentEnabledSetting(..., ENABLED, DONT_KILL_APP)`；选家人显式确保 DISABLED；角色路由
- [ ] UI层：全屏大字角色选择页（"我是长辈"/"我是家人"）；老人端占位桌面；家人端占位工作台
- [ ] 测试：两台真机分别验证 Home 行为；清除数据后角色重置；家人机安装后反复按 Home 无选择弹窗

## 验收标准
- 家人机按 Home 键不出现"选择主屏幕应用"弹窗（spec §8 用例 1 第一条）
- 老人机选长辈后按 Home 直达本 App 占位桌面
- 角色与 device_uuid 重启后保持
- 未选角色前 Launcher 组件始终禁用

# 赞助后端说明

本项目面向生产环境部署的赞助与激活码后端服务已拆分至独立的私有运维仓库维护，以保护生产防刷策略、Webhook 密钥配置与服务器部署细节。

Android 客户端与后端的通信边界（仅发送不可逆匿名设备摘要与激活码/订单号，绝不上传任何录屏内容或个人隐私）及离线 ECDSA P-256 验签逻辑全部在本公开仓库中完全开源可审查，详见：

* 公开赞助原则文档：[notes/sponsorship-plan.md](../notes/sponsorship-plan.md)
* 客户端赞助模块源码：[app/src/main/java/com/callrecorder/screen/sponsor/](../app/src/main/java/com/callrecorder/screen/sponsor/)

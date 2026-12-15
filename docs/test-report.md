# X-chat 第一阶段功能验收

2026-12-15 · [受测版本 25d5a1d5](https://github.com/SMW-Aya/x-chat/commit/25d5a1d52d2a05ca9ff5195362cf49dbdc420a6a) · 通过，可进入第二阶段。

macOS、Corretto 21.0.10、Spring Boot 3.5.13。单实例仅监听 127.0.0.1:18080。内置浏览器用四个同源 iframe 各自加载正式首页，连接真实 WebSocket。后端 BatchTwoCheck 两组检查通过，浏览器 11 组检查通过并显示 COMPLETE。检查时启动及运行日志无 WARN / ERROR。

|操作|预期与实测一致|
|---|---|
|重复开始、游戏命中、先取消|加一分，计时停止，下一人单独等待|
|等待游戏中配对|双方 chatId 相同，游戏退出|
|配对后补发取消|双方结束，收到 CANCELLED 原因|
|四人配两组|组内 ID 相同，组间不同|
|越权、畸形 JSON、空白、4001 字符后互发|拒绝非法请求，四个页面各自仅见本组两条消息|
|双方同时换人|新 ID 一致且变更，拒绝旧消息|
|主动结束再换到第三人|离开者回首页，原搭档只读，新双方配对|
|刷新聊天页|新连接 ID，旧搭档收到离开通知|
|移除等待页、游戏中关闭连接|下一人正常等待，断开时计时停止|
|重新连接、关闭聊天页|能再次匹配，另一端回到只读状态|
|停止一端心跳|默认 45 秒超时策略生效，另一端收到离开通知并能再排队、取消|

队列清理通过后续配对行为验证。移除页面用销毁 iframe 实现，静默断网用停发心跳模拟。只有两人时换人可能再次遇到原搭档，验收要求生成新会话。未覆盖物理断网、真机键盘、真实国家码及公网容量。脱敏结果截图见本次验收对话。

## 复跑

在干净检出目录使用独立端口，测试时不要接入其他用户。验收页只复制到测试构建目录，退出后移除。

```sh
set -e
mvn -q test-compile dependency:build-classpath -Dmdep.outputFile=target/batch-two-classpath
CP="target/classes:$(cat target/batch-two-classpath)"
java -cp "target/test-classes:$CP" com.xchat.BatchTwoCheck
cp src/test/browser/accept.html target/classes/static/
trap 'rm -f target/classes/static/accept.html' EXIT
java -cp "$CP" com.xchat.XChatApplication --server.address=127.0.0.1 --server.port=18080
```

打开 http://127.0.0.1:18080/accept.html 并保持前台，约一分钟后核对 COMPLETE。出现 FAIL 时记录对应断言和服务端日志，关闭页面后再重跑。结束后 Ctrl+C 停服。第二阶段调整页面结构时同步维护 [浏览器测试](../src/test/browser/accept.html) 的元素定位。

## 第二阶段页面回归 · 2026-12-15

按上方步骤复跑，当前脚本含默认心跳超时和完整 30 秒游戏，预留约 90 秒。四客户端 15 组检查均通过，页面显示 COMPLETE。BatchTwoCheck 两组通过。新增检查覆盖 960px 和 320px 下聊天区域宽度、合成输入法选词与 Shift+Enter 事件、更多菜单、游戏计时结束和重开。另在两个独立标签页通过 Enter 互发四条消息，双方文本一致，结束后发起者回到首页。

本次仅用浏览器窄屏模拟手机，仍需真机检查中文输入法、软键盘弹出和收起、触屏点击及安全区。国家信息标注为模拟值。未展示未经统计的在线人数。

确认稿补充：首轮 15 组检查后微调了气泡、顶栏、首页图标与输入框，并移除聊天头像和称呼。原 15 组结果对应微调前的版本，真机验收仍待完成。

## 第三阶段 · 2026-12-15

本地使用 JDK 21、Node 23、Maven。运行 bash scripts/check-admission.sh -o 首次未缓存依赖时去掉 -o。8 组 PASS，覆盖并发抢配、原有协议与慢客户端、心跳、连接数和消息限流、超长帧、可信代理、管理员鉴权和重启后处置。未登录及退出后 401，跨来源 403，错误密钥后立即重试 429。两次有效举报、重复举报、无效会话、驳回、封禁、重启拒绝和解封重连均符合预期。

隔离实例使用临时数据目录，聊天端口 18083，管理端口 19093。浏览器验收页 17 组 PASS 并显示 COMPLETE，包含 HTML 按文本展示及举报回执。后台登录后显示一条待审核测试举报，实时计数随心跳超时变化，退出后回到登录页。重复测试请为每轮使用独立临时目录，或等待 30 秒举报窗口。生产数据目录不得用于验收。本地正式实例验证未登录统计请求返回 401。

CI 入口为 .github/workflows/regression.yml，执行 JS 语法检查及上述 Maven 和双实例脚本。浏览器、真实代理和手机测试单独执行。

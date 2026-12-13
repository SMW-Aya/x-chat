# 第一批开发留档与知识点

## 交付内容

完成匿名双人聊天的实验链路。浏览器连接 `/ws`，服务端按连接识别发送者。用户发送 `match.start` 后进入内存队列，同一连接重复发送只占一个位置。两人配对后收到同一 `chatId` 和各自的搭档模拟国家码。发送 `chat.send` 时，服务端检查当前连接是否属于该会话，再向双方推送 `chat.message`。

本批先做单实例实验页。国家码为固定测试值，先入队者为 CN，后入队者为 JP。取消、换人、心跳超时、按连接的有界出站队列和 AI 陪聊属于后续批次。实验页目前以手工发送 JSON 为主。

## 验收记录

| 项目 | 已有证据 |
|---|---|
| 启动与依赖 | IDEA 成功启动。JDK 17 下执行 `mvn -o -q compile` 通过 |
| WebSocket 与回显 | 两个浏览器连接具有不同的 sessionId，实测消息沿原连接回传 |
| 动作识别与入队去重 | IDEA 日志显示识别 match.start，同一连接连续两次得到 added=true 和 added=false，队列均为 1 |
| 配对 | 浏览器运行期间日志显示队列由 1 到 2 再到 0。后端模拟连接确认双方收到同一 chatId |
| 国家码 | 后端模拟确认 A 收到 JP、B 收到 CN。用户确认浏览器收到更新后的通知 |
| 双向转发与第三方隔离 | 模拟 WebSocket 连接调用实际后端逻辑通过。A、B 双向收到消息。C 使用同一 chatId 发送被拒绝，返回 STALE_CHAT |
| 待补验 | 真实浏览器中的 A、B 双向转发和 C 被拒绝，尚未记录端到端结果 |

## 复现步骤

用 IDEA 运行 `XChatApplication`，或在仓库根目录运行 `mvn spring-boot:run`。打开两个 `http://localhost:8080/ws-demo.html`，各自建立连接。A、B 依次发送：

```json
{"type":"match.start"}
```

核对两边的 `match.found` 是否携带同一个 `chatId`，再把实际值填入下面的消息并发送。检查对方能否收到 `chat.message`，随后从 B 向 A 反向验证。

```json
{"type":"chat.send","chatId":"替换成实际值","text":"你好"}
```

第三个页面 C 只建立连接，直接发送同样的聊天请求。预期 C 收到 `STALE_CHAT`，A、B 的消息列表没有新增这条消息。

## 知识点

| 概念 | 在 X-chat 中怎么用 |
|---|---|
| Maven 与 classpath | Maven 读 pom.xml 并提供 Spring 依赖。IDEA 导入 Maven 项目后也会准备类路径。直接 javac 单个源码文件会找不到 Spring 类 |
| HTTP 与 WebSocket | HTTP 用来获取实验页。浏览器与服务端建立 WebSocket 后，双方可沿该连接发送消息 |
| 回调与回显 | Java 收到文字时得到消息与发件连接。浏览器的 message 监听器只在收到服务端消息时更新列表 |
| sessionId 与 chatId | sessionId 标识一条连接。chatId 标识两条连接所属的共同对话。配对后，同一个 chatId 会发给双方 |
| 事件协议 | JSON 的 type 区分 match.start 和 chat.send。后端用 type 决定处理动作 |
| FIFO 与去重 | LinkedHashMap 保持入队顺序，putIfAbsent 用连接 ID 去重。锁保护出队、建会话和成员索引的更新 |
| 状态锁与发送 | 匹配状态在锁内更新，网络写入放在状态锁外。当前按连接串行发送，后续会补事件顺序和发送失败的完整处理 |
| 成员校验 | 按实际发件连接查会话，再比对 chatId。第三方即使知道同一个 ID，也通过不了成员校验 |
| 排查顺序 | 先看应用是否启动和端口是否正确，再看连接日志、接收日志和浏览器显示。修改 Java 后重启进程，刷新页面只会重新加载页面和连接 |

## 面试复述

我先用两个浏览器验证 WebSocket 双向通路，再用连接 ID 去重并维护先进先出的等待队列。第二个人加入时，在同一临界区内完成出队和创建会话。转发消息时按真实连接找会话，再校验 chatId。模拟第三个连接提交同一个 chatId 时，服务端返回 STALE_CHAT，双方都收不到该消息。

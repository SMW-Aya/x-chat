# 第三阶段 · 地区与限流

默认直连使用 WebSocket 远端地址，忽略客户端提供的地区和转发头。match.found 增加 regionSource（proxy 或 unknown），未知时 peerCountryCode 为空字符串。地区表示代理推断的网络出口位置，不能证明国籍。

| 参数 | 默认值 | 作用 |
|---|---|---|
| xchat.trusted-proxy | 空 | 仅允许单个指定直连代理 IP |
| xchat.max-connections-per-ip | 8 | 同一 IP 的活跃连接数上限，拒绝时关闭码 1008 |
| xchat.chat-burst | 8 | 每连接 chat.send 令牌桶容量 |
| xchat.chat-per-second | 3 | 每秒补充令牌数，超限返回 RATE_LIMITED，不转发 |

部署时限制后端仅允许代理访问，保留原始 TCP 对端地址，不启用自动改写 remote address 的转发头处理。代理必须覆盖 X-Real-IP 和 X-Chat-Country，前者使用经过验证的客户端 IP，后者来自代理 GeoIP 的大写 ISO 两字母码，无来源时清空。未满足这些条件保持默认直连。可信代理缺失有效 IP 会拒绝连接。尚未接入生产 GeoIP。

WebSocket 文本上限设为 32768，聊天正文仍限 4000 个 Java UTF-16 代码单元。限制在单实例内生效，重新连接会重新分配消息桶，握手频率及非聊天事件尚未单独限流。

## 2026-12-15 验证

在 macOS 上执行 bash scripts/check-admission.sh -o（首次下载依赖时去掉 -o）。脚本先跑 BatchTwoCheck，再用 18081 和 18082 启动两个临时实例。直连模式下两个不同转发头仍共享 IP 配额，第三条连接被拒，断开后新连接成功。突发容量和补充率均设为 1，连续第二条消息被拒，1.1 秒后正常投递。40000 个 ASCII 字符触发 1009。模拟代理模式下同 IP 被限，不同 IP 正常配对，CN 传给对方，XX 回退未知。以上测试及原有回归均通过。

举报处置、运行监控和自动化脚本见[站点管理](owner.md)。真实代理、共享网络阈值和真机键盘待验证。

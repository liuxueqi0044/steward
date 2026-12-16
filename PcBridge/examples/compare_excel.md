# 两份报价单对比演练

本目录的两份 Excel 文件只含合成数据。示例技能 `compare_excel.json` 初始停用。整个过程不需要模型密钥，也不会发送聊天消息。

1. 启动已配对的电脑桥接端，复制 `quotes-old.xlsx` 到电脑的 `mailbox/inbox/files/quotes-old.xlsx`。请保留原文件名。
2. 复制 `compare_excel.json`，把副本的 `enabled` 改为 `true`，放到 `mailbox/skills/compare_excel.json`。等待手机接收技能。
3. 手机开启自动执行，将 `quotes-new.xlsx` 导入 Steward，或在已授权监听的文件夹中新增该文件。技能会匹配文件名中的 `quotes-new.xlsx`。
4. 核对电脑端的 `mailbox/inbox/<task_id>.json` 和同名 Markdown 简报。待上传与对比完成后，打开 `mailbox/outbox/files/diff_<task_id>_<摘要>.xlsx`。

差异表应恰有两条数据。C2 的单价由 120 变为 135，C4 由 88 变为 72。C3 两版均为 57，不会出现在差异表中。

技能的 `pc_rpc.attachments` 先指定电脑上已有的旧表，手机上传的新表排在其后。两表次序决定差异表的原值和新值。如果需要停用此技能，重新将 `enabled=false` 的同名原件写入电脑技能目录。

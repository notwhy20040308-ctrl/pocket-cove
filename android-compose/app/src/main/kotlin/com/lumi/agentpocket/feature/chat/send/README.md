# 会话消息发送

[SessionMessageSubmission.kt](SessionMessageSubmission.kt) 负责普通发送。已发送输入的编辑横幅交给 [SessionComposerEdits.kt](SessionComposerEdits.kt)，沿用通用轮次的确认、原输入定位和回执。补载更早历史时，仍按所选输入和会话身份校验。

[ComposerEditSubmissionTest.kt](../../../../../../../../test/kotlin/com/lumi/agentpocket/ComposerEditSubmissionTest.kt) 核对定位、撤权、原号和草稿恢复。[ComposerEditInteractionTest.kt](../../../../../../../../androidTest/kotlin/com/lumi/agentpocket/ComposerEditInteractionTest.kt) 在两个皮肤的编辑提交路径核对实际请求。

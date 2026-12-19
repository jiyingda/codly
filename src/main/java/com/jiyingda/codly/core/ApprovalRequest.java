package com.jiyingda.codly.core;

/** 预览仅供本地审批界面使用，不写入轨迹。 */
public record ApprovalRequest(String summary, ExecutionPermission permission, ApprovalScope scope, String preview) {
    public ApprovalRequest(String summary, ExecutionPermission permission, ApprovalScope scope) {
        this(summary, permission, scope, null);
    }
}

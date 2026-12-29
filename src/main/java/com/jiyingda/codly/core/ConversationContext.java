package com.jiyingda.codly.core;

import com.jiyingda.codly.data.Message;
import com.jiyingda.codly.llm.LlmProvider;
import com.jiyingda.codly.skill.Skill;
import com.jiyingda.codly.systeminfo.SystemInfoManager;
import java.util.Objects;
import java.util.function.Predicate;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 与用户界面无关的会话上下文：消息、工作区、Skills、确认策略和取消信号。
 */
public class ConversationContext {

    private Message systemPrompt;
    private final List<Message> memory;
    private volatile LlmProvider llmClient;
    private volatile Path startupPath;
    private volatile SystemInfoManager systemInfo;
    private java.util.function.Function<ApprovalRequest, ApprovalDecision> confirmation = request -> ApprovalDecision.DENY;
    private final java.util.Set<String> sessionApprovals = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile ApprovalPolicy approvalPolicy = ApprovalPolicy.ASK;
    private volatile CancellationToken cancellation = new CancellationToken();
    private volatile boolean shouldQuit;
    private volatile java.util.function.Consumer<ToolEvent> toolEvents;
    private volatile java.util.function.Consumer<TraceEvent> traceEvents;
    private final Map<String, String> toolTraceIds = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile ToolEvent activeTool;
    private final TaskProgress progress = new TaskProgress();
    public boolean canStartTool() {
        return !cancellation.isCancelled() && !progress.pending();
    }
    public TaskProgress progress() { return progress; }
    private final ChangeJournal changes = new ChangeJournal();
    public ChangeJournal changes() { return changes; }
    public String toolId() { return activeTool == null ? null : activeTool.id(); }
    private Path configRoot;
    private com.jiyingda.codly.context.ProjectContext project;
    private Path projectWorkspace;
    private final com.jiyingda.codly.context.ContextBudget budget=new com.jiyingda.codly.context.ContextBudget();
    private com.alibaba.fastjson.JSONObject executionOptions=new com.alibaba.fastjson.JSONObject();
    private com.jiyingda.codly.task.TaskManager tasks;
    public void configureRuntime(Path configRoot,com.alibaba.fastjson.JSONObject contextOptions,com.alibaba.fastjson.JSONObject executionOptions){this.configRoot=configRoot;budget.configure(contextOptions);this.executionOptions=executionOptions;
        changes.setRetentionDays(executionOptions == null ? 0 : executionOptions.getIntValue("checkpointDays"));
    }
    public com.jiyingda.codly.context.ContextBudget budget(){return budget;}
    public com.alibaba.fastjson.JSONObject executionOptions(){return executionOptions;}
    public synchronized com.jiyingda.codly.context.ProjectContext project(){
        if(configRoot==null)return null;
        if(project==null||!startupPath.equals(projectWorkspace)){project=new com.jiyingda.codly.context.ProjectContext(startupPath,configRoot);projectWorkspace=startupPath;}
        return project;
    }
    public synchronized com.jiyingda.codly.task.TaskManager tasks(){
        if(tasks==null)try{tasks=new com.jiyingda.codly.task.TaskManager(configRoot==null?java.nio.file.Files.createTempDirectory("codly-tasks-"):configRoot.resolve("tasks"),configRoot!=null);}
        catch(java.io.IOException error){throw new IllegalStateException("无法初始化任务日志："+error.getMessage());}return tasks;
    }
    public synchronized void closeTasks(){if(tasks!=null)tasks.close();}
    public synchronized int runningTasks(){return tasks==null?0:(int)tasks.list().stream().filter(job->"RUNNING".equals(job.get("state"))).count();}
    public java.util.function.Consumer<String> processOutputSink(){ToolEvent event=activeTool;return text->{if(event!=null)emitTool(new ToolEvent(event.id(),event.name(),event.arguments(),text,ToolEvent.State.OUTPUT));};}
    /** 当前会话已激活的 skill,按激活顺序,去重 */
    private final Map<String, Skill> activeSkills = new LinkedHashMap<>();

    public ConversationContext(List<Message> memory, LlmProvider llmClient, Path startupPath) {
        this.memory = memory;
        this.llmClient = llmClient;
        this.startupPath = startupPath.toAbsolutePath().normalize();
        this.systemInfo = SystemInfoManager.forWorkspace(this.startupPath);
    }

    public List<Message> getMemory() {
        return memory;
    }

    public LlmProvider getLlmClient() {
        return llmClient;
    }

    public void setLlmClient(LlmProvider provider) {
        this.llmClient = Objects.requireNonNull(provider);
    }

    public void replaceActiveSkills(List<Skill> skills) {
        activeSkills.clear();
        skills.forEach(this::activateSkill);
    }

    public SystemInfoManager getSystemInfo() {
        return systemInfo;
    }

    public Path getStartupPath() {
        return startupPath;
    }

    /** 仅由 ChatSession 在保存并清空上一段对话后调用。 */
    void switchWorkspace(Path workspace) {
        if (llmClient != null) llmClient.resetConversation();
        startupPath = workspace;
        systemInfo = SystemInfoManager.forWorkspace(workspace);
        systemPrompt = null;
        cancellation = new CancellationToken();
    }

    public void setConfirmation(Predicate<String> confirmation) {
        Objects.requireNonNull(confirmation);
        setApprovalHandler(request -> confirmation.test(request.summary()) ? ApprovalDecision.ALLOW_ONCE : ApprovalDecision.DENY);
    }

    public void setApprovalHandler(java.util.function.Function<ApprovalRequest, ApprovalDecision> handler) {
        confirmation = Objects.requireNonNull(handler);
    }

    public boolean confirm(String summary) {
        return confirm(null, null, summary);
    }

    public void setApprovalPolicy(ApprovalPolicy policy) {
        approvalPolicy = Objects.requireNonNull(policy);
    }

    public ApprovalPolicy getApprovalPolicy() { return approvalPolicy; }

    public boolean confirm(String tool, String arguments, String summary) {
        return confirm(tool, arguments, summary, null, false);
    }

    public boolean confirm(String tool, String arguments, String summary,
                           java.util.function.Supplier<String> preview, boolean changed) {
        var token = cancellation;
        if (token.isCancelled()) return false;
        ApprovalScope scope = ApprovalScope.forOperation(tool, arguments, summary, startupPath);
        boolean remembered = sessionApprovals.contains(scope.key());
        if (!changed && (approvalPolicy.approves(tool, arguments, startupPath) || remembered)) {
            emitTrace(TraceEvent.of(TraceEvent.newId(), TraceEvent.Kind.APPROVAL, TraceEvent.Phase.COMPLETE,
                    remembered ? "会话授权" : "自动批准", "授权来源：" + (remembered ? scope.description() : approvalPolicy.description()) + "\n" + summary));
            return !token.isCancelled();
        }
        ExecutionPermission level = ExecutionPermission.classify(tool, arguments, startupPath);
        String approvalId = TraceEvent.newId();
        emitTrace(TraceEvent.of(approvalId, TraceEvent.Kind.APPROVAL, TraceEvent.Phase.START, "等待用户批准", level.label() + "\n" + summary + "\n可记忆范围：" + scope.description()));
        ApprovalDecision decision = confirmation.apply(new ApprovalRequest(
                (changed ? "文件已变化，请重新确认。\n" : "") + "权限级别：" + level.label() + "\n" + summary,
                level, scope, preview == null ? null : preview.get()));
        boolean denied = token.isCancelled() || decision == null || decision == ApprovalDecision.DENY;
        emitTrace(TraceEvent.of(approvalId, TraceEvent.Kind.APPROVAL,
                token.isCancelled() ? TraceEvent.Phase.CANCELLED : denied ? TraceEvent.Phase.FAILED : TraceEvent.Phase.COMPLETE,
                denied ? "未批准执行" : "已批准执行", "\n批准结果：" + (denied ? "拒绝或取消" : decision == ApprovalDecision.ALLOW_SESSION ? "本会话类似操作不再申请" : "仅本次允许")));
        if (denied) return false;
        if (decision == ApprovalDecision.ALLOW_SESSION) sessionApprovals.add(scope.key());
        return true;
    }

    public void setToolEvents(java.util.function.Consumer<ToolEvent> listener) {
        toolEvents = listener;
    }

    public boolean hasToolEvents() { return toolEvents != null; }

    public void emitTool(ToolEvent event) {
        if (toolEvents != null) toolEvents.accept(event);
        if(event.state()==ToolEvent.State.REQUESTED)activeTool=event;
        if (traceEvents == null) return;
        if(event.state()==ToolEvent.State.OUTPUT){String id=toolTraceIds.get(event.id());if(id!=null)emitTrace(TraceEvent.of(id,TraceEvent.Kind.TOOL,TraceEvent.Phase.APPEND,"工具输出 · "+event.name(),event.result()));return;}
        if (event.state() == ToolEvent.State.REQUESTED) {
            String id = TraceEvent.newId();
            toolTraceIds.put(event.id(), id);
            emitTrace(TraceEvent.of(id, TraceEvent.Kind.TOOL, TraceEvent.Phase.START, "工具调用 · " + event.name(), "参数\n" + event.arguments()));
        } else {
            String id = toolTraceIds.remove(event.id());
            if (id == null) id = TraceEvent.newId();
            boolean failed = event.failed();
            emitTrace(TraceEvent.of(id, TraceEvent.Kind.TOOL, event.state() == ToolEvent.State.CANCELLED ? TraceEvent.Phase.CANCELLED
                    : failed ? TraceEvent.Phase.FAILED : TraceEvent.Phase.COMPLETE, "工具调用 · " + event.name(), "\n\n返回结果 · " + event.state() + "\n" + event.result()));
        }
    }

    public void setTraceEvents(java.util.function.Consumer<TraceEvent> listener) { traceEvents = listener; toolTraceIds.clear(); }
    public java.util.function.Consumer<TraceEvent> traceListener() { return traceEvents; }
    public void emitTrace(TraceEvent event) { if (traceEvents != null) traceEvents.accept(event); }

    public CancellationToken cancellation() {
        return cancellation;
    }

    void beginTurn(CancellationToken token) {
        cancellation = Objects.requireNonNull(token);
    }

    void endTurn(CancellationToken token) {
        if (cancellation == token) cancellation = new CancellationToken();
        activeTool=null;
    }

    public Message getSystemPrompt() {
        return systemPrompt;
    }
    public void setSystemPrompt(Message systemPrompt) {
        this.systemPrompt = systemPrompt;
    }

    public void resetMemory() {
        sessionApprovals.clear();
        memory.clear();
        activeSkills.clear();
    }

    public List<Skill> getActiveSkills() {
        return new ArrayList<>(activeSkills.values());
    }

    /** @return true 表示新激活,false 表示已激活过 */
    public boolean activateSkill(Skill skill) {
        return activeSkills.put(skill.getName(), skill) == null;
    }

    public boolean deactivateSkill(String name) {
        return activeSkills.remove(name) != null;
    }

    public boolean isSkillActive(String name) {
        return activeSkills.containsKey(name);
    }

    /**
     * 把所有激活 skill 的完整正文拼成 system prompt 片段。
     * 无激活 skill 时返回空串。
     */
    public String activeSkillsPromptSection() {
        if (activeSkills.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("\n\n## Active Skills\n");
        sb.append("以下 skill 已被用户激活,请在本轮对话中遵循其说明:\n\n");
        for (Skill s : activeSkills.values()) {
            sb.append(s.toFullPromptSection()).append("\n\n");
        }
        return sb.toString();
    }

    public boolean shouldQuit() {
        return shouldQuit;
    }

    public void setShouldQuit(boolean shouldQuit) {
        this.shouldQuit = shouldQuit;
    }
}

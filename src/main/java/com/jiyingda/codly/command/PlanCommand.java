package com.jiyingda.codly.command;

import picocli.CommandLine;

@CommandLine.Command(name = "/plan", description = "查看进度，或输入目标生成只读计划")
public final class PlanCommand implements CliCommand {
    @CommandLine.Option(names = "--end") private boolean end;
    @CommandLine.Parameters(arity = "0..*") private String[] goal = new String[0];

    public boolean execute(CommandContext context) {
        if (end && goal.length != 0) throw new IllegalArgumentException("/plan --end 不接受额外参数");
        if (end) context.getSession().progress().endPlan();
        context.getCliActions().plan(String.join(" ", goal));
        return false;
    }

    @CommandLine.Command(name = "/continue", description = "确认执行计划或继续未完成任务")
    public static final class Continue implements CliCommand {
        @CommandLine.Parameters(arity = "0..1") private Integer step;
        public boolean execute(CommandContext context) {
            if (step != null) context.getSession().progress().retry(step);
            context.getCliActions().plan(null);
            return false;
        }
    }
}

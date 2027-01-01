package com.jiyingda.codly.command;

import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

@Command(name = "/help", description = "查看常用命令，/help all 查看全部")
public class HelpCommand implements Runnable, CliCommand {

    @Parameters(index = "0", arity = "0..1")
    private String selection;

    @Override
    public void run() {}

    @Override
    public boolean execute(CommandContext ctx) {
        if (selection == null) {
            System.out.println("""
                    对话  /resume 历史    /clear 新对话
                    任务  /plan 计划      /continue 继续
                    文件  /diff 变更      /undo 撤销
                    设置  /model 模型     /permissions 权限
                    详情  /context 用量   /trace 轨迹
                    /help all 全部命令    /quit 退出""");
        } else if ("all".equalsIgnoreCase(selection)) {
            System.out.println(CommandDispatcher.helpText());
        } else {
            throw new IllegalArgumentException("用法：/help [all]");
        }
        return false;
    }
}

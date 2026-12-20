package com.jiyingda.codly.command;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** 轮次从 1 开始。未指定轮次时，查看整个会话或撤销最后一轮。 */
public final class ChangeCommands {
    private ChangeCommands() {}

    @Command(name = "/diff", description = "查看会话差异和验证结果，可用 --turn 指定轮次")
    public static final class Diff implements CliCommand {
        @Option(names = "--turn") private Integer turn;
        @Parameters(arity = "0..1") private String file;

        @Override public boolean execute(CommandContext context) {
            context.getCliActions().diff(turn, file);
            return false;
        }
    }

    @Command(name = "/undo", description = "撤销最后一轮或 --turn 指定轮次的文件变更")
    public static final class Undo implements CliCommand {
        @Option(names = "--turn") private Integer turn;
        @Parameters(arity = "0..1") private String file;

        @Override public boolean execute(CommandContext context) {
            context.getCliActions().restoreFiles(turn, file, false);
            return false;
        }
    }

    @Command(name = "/rewind", description = "将文件恢复到指定轮结束时，保留对话")
    public static final class Rewind implements CliCommand {
        @Parameters(index = "0") private int turn;
        @Parameters(index = "1", arity = "0..1") private String file;

        @Override public boolean execute(CommandContext context) {
            context.getCliActions().restoreFiles(turn, file, true);
            return false;
        }
    }
}

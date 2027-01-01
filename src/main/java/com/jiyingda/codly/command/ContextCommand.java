package com.jiyingda.codly.command;
import picocli.CommandLine;
@CommandLine.Command(name="/context",description="查看用量、上下文预算和项目规则")
public final class ContextCommand implements CliCommand {public boolean execute(CommandContext context){context.getCliActions().context();return false;}}

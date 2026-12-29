package com.jiyingda.codly.command;

import com.jiyingda.codly.llm.GatewayLlmClient;
import picocli.CommandLine.Option;
import com.jiyingda.codly.llm.ModelSelector;
import picocli.CommandLine.Command;

@Command(name = "/model", description = "列出并切换当前使用的模型")
public class ModelCommand implements Runnable, CliCommand {

    @Option(names = "--refresh")
    private boolean refresh;

    @Override
    public void run() {}

    @Override
    public boolean execute(CommandContext ctx) {
        var client = ctx.getLlmClient();
        if (refresh) {
            if (!(client instanceof GatewayLlmClient gateway)) {
                System.err.println("仅 OpenAI 兼容网关支持刷新模型。");
                return false;
            }
            try { gateway.refreshModels(); }
            catch (java.io.IOException e) {
                System.err.println("获取模型失败，保留现有列表。" + e.getMessage());
                return false;
            }
        }
        String chosen;
        if (ctx.getTerminal() != null) {
            chosen = ModelSelector.select(client.getAvailableModels(), ctx.getLlmClient().getModel(), ctx.getTerminal());
        } else {
            chosen = ModelSelector.select(client.getAvailableModels(), ctx.getLlmClient().getModel());
        }
        if (chosen != null) {
            ctx.getLlmClient().setModel(chosen);
        }
        return false;
    }
}

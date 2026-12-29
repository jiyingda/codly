package com.jiyingda.codly.command;

import com.jiyingda.codly.config.ConfigException;
import com.jiyingda.codly.llm.GatewayLlmClient;
import com.jiyingda.codly.llm.LlmClient;
import picocli.CommandLine;

@CommandLine.Command(name = "/provider", description = "查看或切换当前模型服务商")
public final class ProviderCommand implements CliCommand {
    @CommandLine.Parameters(arity = "0..1")
    private String provider;

    @Override public boolean execute(CommandContext ctx) {
        var current = ctx.getLlmClient();
        if (provider != null && !provider.equals(current.providerId())) {
            try {
                var next = LlmClient.createForProvider(provider, null);
                ctx.setLlmClient(next);
                current.close();
                current = next;
            } catch (ConfigException error) {
                System.err.println(error.getMessage());
                return false;
            }
        }
        String name = current instanceof GatewayLlmClient gateway ? gateway.name() + " · " : "";
        System.out.println(name + current.providerId() + " · " + current.getModel()
                + "（/provider qwen | deepseek | openai-compatible，仅本次运行）");
        return false;
    }
}

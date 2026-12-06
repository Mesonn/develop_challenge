package io.github.mesonn.dicomgateway.web;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.mesonn.dicomgateway.bridgelink.ChannelDeployer;
import io.github.mesonn.dicomgateway.bridgelink.ChannelDeployer.DeployResult;
import io.github.mesonn.dicomgateway.config.BridgeLinkProperties;
import io.github.mesonn.dicomgateway.pull.PacsClient;
import io.github.mesonn.dicomgateway.pull.PacsException;
import io.github.mesonn.dicomgateway.pull.PullRound;
import io.github.mesonn.dicomgateway.pull.StudyPuller;
import io.github.mesonn.dicomgateway.settings.GatewaySettingsStore;
import io.github.mesonn.dicomgateway.settings.InvalidSettingsException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The configuration UI (http://localhost:8080): edit the channel and pull settings, deploy the channel to BridgeLink,
 * test the PACS connection, start a pull round. Plain HTML forms, no JavaScript.
 *
 * After a successful POST the browser is redirected back to the page (post/redirect/get), so a reload does not
 * submit the form twice.
 */
@Controller
public class SettingsController {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    private final GatewaySettingsStore store;
    private final ChannelDeployer deployer;
    private final StudyPuller puller;
    private final PacsClient pacs;
    private final BridgeLinkProperties bridgeLink;

    public SettingsController(GatewaySettingsStore store, ChannelDeployer deployer, StudyPuller puller,
                              PacsClient pacs, BridgeLinkProperties bridgeLink) {
        this.store = store;
        this.deployer = deployer;
        this.puller = puller;
        this.pacs = pacs;
        this.bridgeLink = bridgeLink;
    }

    @GetMapping("/")
    public String page(Model model) {
        if (!model.containsAttribute("values")) {
            model.addAttribute("values", GatewaySettingsStore.values(store.current()));
        }
        model.addAttribute("lastDeploy", describe(deployer.lastResult()));
        model.addAttribute("lastRound", describe(puller.lastRound()));
        model.addAttribute("bridgeLinkUrl", bridgeLink.url());
        model.addAttribute("settingsFile", store.file().normalize()); // as configured: no user names
        return "settings";
    }

    /** Save; with action=deploy also deploy the channel. Invalid input: the page again, with the typed values. */
    @PostMapping("/settings")
    public String save(@RequestParam Map<String, String> form, @RequestParam(defaultValue = "save") String action,
                       Model model, RedirectAttributes redirect) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String key : GatewaySettingsStore.KEYS) {
            values.put(key, form.getOrDefault(key, ""));
        }
        values.put(GatewaySettingsStore.PULL_ENABLED, String.valueOf(form.containsKey(GatewaySettingsStore.PULL_ENABLED)));
        try {
            store.save(values);
        } catch (InvalidSettingsException e) {
            model.addAttribute("values", values);
            model.addAttribute("errors", e.problems());
            return page(model);
        }
        if ("deploy".equals(action)) {
            report(redirect, deployer.deploy());
        } else {
            redirect.addFlashAttribute("info", List.of("Saved. Pull settings apply now; channel settings after "
                    + "\"Save and deploy\"."));
        }
        return "redirect:/";
    }

    @PostMapping("/deploy")
    public String deploy(RedirectAttributes redirect) {
        report(redirect, deployer.deploy());
        return "redirect:/";
    }

    @PostMapping("/pull/echo")
    public String echo(RedirectAttributes redirect) {
        var settings = store.current().pull();
        try {
            pacs.echo(settings);
            redirect.addFlashAttribute("info", List.of("C-ECHO to " + settings.pacs() + " as " + settings.aeTitle()
                    + ": OK"));
        } catch (PacsException e) {
            redirect.addFlashAttribute("errors", List.of("C-ECHO failed: " + e.getMessage()));
        }
        return "redirect:/";
    }

    @PostMapping("/pull/now")
    public String pullNow(RedirectAttributes redirect) {
        puller.pullSoon();
        redirect.addFlashAttribute("info", List.of("Pull round starts within 5 seconds; reload the page for the result."));
        return "redirect:/";
    }

    private static String describe(DeployResult deploy) {
        if (deploy == null) {
            return "none since the app started";
        }
        return time(deploy.at()) + (deploy.ok() ? " OK: " : " FAILED: ") + deploy.message();
    }

    private static String describe(PullRound round) {
        if (round == null) {
            return "none since the app started";
        }
        if (round.error() != null) {
            return time(round.startedAt()) + " FAILED: " + round.error();
        }
        return time(round.startedAt()) + ": " + round.found() + " studies found, " + round.moved() + " moved, "
                + round.alreadyArchived() + " already archived, " + round.inProgress() + " in progress, "
                + round.failed() + " failed";
    }

    private static String time(Instant instant) {
        return TIME.format(instant);
    }

    private static void report(RedirectAttributes redirect, DeployResult result) {
        redirect.addFlashAttribute(result.ok() ? "info" : "errors", List.of("Deploy: " + result.message()));
    }
}

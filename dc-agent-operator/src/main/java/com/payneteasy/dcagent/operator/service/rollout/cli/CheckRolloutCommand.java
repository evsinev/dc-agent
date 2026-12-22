package com.payneteasy.dcagent.operator.service.rollout.cli;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.payneteasy.dcagent.operator.IOperatorStartupConfig;
import com.payneteasy.dcagent.operator.service.app.impl.AppServiceImpl;
import com.payneteasy.dcagent.operator.service.config.impl.OperatorConfigServiceImpl;
import com.payneteasy.dcagent.operator.service.git.impl.RepoInspector;
import com.payneteasy.dcagent.operator.service.rollout.files.RolloutFiles;
import com.payneteasy.dcagent.operator.service.rollout.resolve.HostLookup;
import com.payneteasy.dcagent.operator.service.rollout.resolve.RolloutResolver;
import com.payneteasy.dcagent.operator.service.rollout.validate.RolloutValidation;
import com.payneteasy.dcagent.operator.service.rollout.validate.RolloutValidator;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutParser;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutProblem;
import com.payneteasy.dcagent.operator.service.taskcreate.impl.TaskCreateServiceImpl;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * {@code java -jar dc-operator.jar check-rollout}: checks rollout files together with the apps,
 * tasks and hosts of a config repository. Works offline and changes nothing; made for the agents
 * that write rollouts and for CI of the config repository.
 */
public class CheckRolloutCommand {

    public static final String NAME = "check-rollout";

    public static final int OK       = 0;
    public static final int PROBLEMS = 1;
    public static final int USAGE    = 2;

    private static final String USAGE_TEXT = """
            Usage: java -jar dc-operator.jar check-rollout [--json] [--repo DIR] [FILE | NAME | -]...

              FILE | NAME | -  a YAML file, the name of a rollout in rollouts/, or - for stdin;
                               without arguments every file of rollouts/ is checked
              --json           print the result as JSON
              --repo DIR       the config repository with apps/, tasks/ and rollouts/ (default: REPO_DIR or .)

            Host names are checked only where the operator config (CONFIG_FILE) is, that is on the operator:
            the file holds agent keys and does not belong in the repository.

            Exit code: 0 - no problems, 1 - there are problems, 2 - wrong arguments.
            """;

    private final IOperatorStartupConfig startup;
    private final InputStream            in;
    private final PrintStream            out;
    private final PrintStream            err;
    private final Gson                   gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public CheckRolloutCommand(IOperatorStartupConfig aStartup, InputStream aIn, PrintStream aOut, PrintStream aErr) {
        startup = aStartup;
        in      = aIn;
        out     = aOut;
        err     = aErr;
    }

    /** @return the exit code */
    public int run(List<String> aArguments) {
        try {
            Arguments arguments = Arguments.parse(aArguments);
            if (arguments.help) {
                out.print(USAGE_TEXT);
                return OK;
            }
            CheckRolloutResult result = check(arguments);
            if (arguments.json) {
                out.println(gson.toJson(result));
            } else {
                print(result);
            }
            return result.valid() ? OK : PROBLEMS;
        } catch (UsageException e) {
            err.println(e.getMessage());
            err.print(USAGE_TEXT);
            return USAGE;
        }
    }

    private CheckRolloutResult check(Arguments aArguments) {
        File         repoDir  = aArguments.repo != null ? aArguments.repo : startup.getRepoDir();
        File         appsDir  = directory(repoDir, startup.appsDir());
        File         tasksDir = directory(repoDir, startup.tasksDir());
        RolloutFiles files    = new RolloutFiles(new File(repoDir, startup.rolloutsDir()));
        List<String> warnings = new ArrayList<>();

        OperatorConfigServiceImpl hosts = hosts();

        RolloutResolver resolver = new RolloutResolver(new AppServiceImpl(appsDir), new TaskCreateServiceImpl(tasksDir)
                , hosts == null ? null : new HostLookup(hosts));
        RolloutValidator validator = new RolloutValidator(resolver, new RepoInspector(repoDir), startup.getJettyContext());

        List<RolloutValidation> validations = new ArrayList<>();
        if (aArguments.files.isEmpty()) {
            files.names().forEach(it -> validations.add(validator.validate(it, files.read(it).orElseThrow())));
            files.ignoredFiles().forEach(it -> validations.add(ignored(it)));
            if (validations.isEmpty()) {
                warnings.add("No files in " + new File(repoDir, startup.rolloutsDir()));
            }
        }
        for (String file : aArguments.files) {
            validations.add(validator.validate(file, read(file, files)));
        }
        return new CheckRolloutResult(validations.stream().allMatch(RolloutValidation::valid), hosts != null, warnings, validations);
    }

    /** {@code null} without the config: it holds agent keys, so it is normally only on the operator. */
    private OperatorConfigServiceImpl hosts() {
        if (!startup.getConfigFile().isFile()) {
            return null;
        }
        OperatorConfigServiceImpl hosts = new OperatorConfigServiceImpl(startup.getConfigFile(), null);
        try {
            hosts.readConfig();
        } catch (RuntimeException e) {
            // without the cause: it may quote the file
            throw new UsageException("Cannot read the operator config " + startup.getConfigFile());
        }
        return hosts;
    }

    private static RolloutValidation ignored(String aFile) {
        return new RolloutValidation(aFile, false, null
                , List.of(new RolloutProblem(0, "The operator does not read this file: the name must be <name>.yaml, where <name> matches " + RolloutParser.NAME.pattern())), List.of(), List.of(), null);
    }

    private String read(String aFile, RolloutFiles aFiles) {
        if ("-".equals(aFile)) {
            try {
                return new String(in.readNBytes(RolloutParser.MAX_BYTES + 1), UTF_8);
            } catch (IOException e) {
                throw new UsageException("Cannot read stdin: " + e.getMessage());
            }
        }
        File file = new File(aFile);
        if (file.isFile()) {
            return RolloutFiles.read(file);
        }
        return aFiles.read(aFile).orElseThrow(() -> new UsageException("No such file or rollout: " + aFile));
    }

    private static File directory(File aRepo, String aName) {
        File dir = new File(aRepo, aName);
        if (!dir.isDirectory()) {
            throw new UsageException("No directory " + dir + "; point --repo to the config repository");
        }
        return dir;
    }

    private void print(CheckRolloutResult aResult) {
        aResult.warnings().forEach(it -> out.println("warning: " + it));
        if (!aResult.hostsChecked()) {
            out.println("note: host names are not checked here, the operator checks them in the preview");
        }
        for (RolloutValidation rollout : aResult.rollouts()) {
            out.println((rollout.valid() ? "ok       " : "INVALID  ") + rollout.file());
            rollout.problems().forEach(it -> out.println("  error" + line(it) + ": " + it.message()));
            rollout.warnings().forEach(it -> out.println("  warning" + line(it) + ": " + it.message()));
        }
    }

    private static String line(RolloutProblem aProblem) {
        return aProblem.line() > 0 ? " line " + aProblem.line() : "";
    }

    private static final class Arguments {
        private boolean            json;
        private boolean            help;
        private File               repo;
        private final List<String> files = new ArrayList<>();

        private static Arguments parse(List<String> aArguments) {
            Arguments arguments = new Arguments();
            for (int i = 0; i < aArguments.size(); i++) {
                String argument = aArguments.get(i);
                switch (argument) {
                    case "--json"       -> arguments.json   = true;
                    case "--help", "-h" -> arguments.help   = true;
                    case "--repo"       -> arguments.repo   = new File(value(aArguments, ++i, argument));
                    default             -> arguments.addFile(argument);
                }
            }
            return arguments;
        }

        private void addFile(String aArgument) {
            if (aArgument.startsWith("-") && !"-".equals(aArgument)) {
                throw new UsageException("Unknown option " + aArgument);
            }
            files.add(aArgument);
        }

        private static String value(List<String> aArguments, int aIndex, String aOption) {
            if (aIndex >= aArguments.size()) {
                throw new UsageException(aOption + " needs a value");
            }
            return aArguments.get(aIndex);
        }
    }

    private static final class UsageException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private UsageException(String aMessage) {
            super(aMessage);
        }
    }
}

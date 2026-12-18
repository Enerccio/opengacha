package org.opengacha.config;

import java.util.List;

/** The configuration can't be used. Lists every problem found, each with file, line and path. */
public class InvalidConfigException extends RuntimeException {

    private final List<Problem> problems;

    public InvalidConfigException(List<Problem> problems) {
        super("The configuration has " + problems.size() + " problem(s):\n - "
                + String.join("\n - ", problems.stream().map(Problem::toString).toList()));
        this.problems = List.copyOf(problems);
    }

    public List<Problem> problems() {
        return problems;
    }
}

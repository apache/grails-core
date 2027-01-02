description("Executes Grails commands") {
    usage "grails run-command"
    argument name: "Command Name", description: "The name of the command to be executed"
}
try {

    def raw = commandLine.rawArguments.toList()
    // Match the shell parser's trimming and optional surrounding double quotes
    // when locating options, but keep the original delegated tokens for Gradle.
    def normalized = raw.collect { it.trim().replaceFirst(/^"(.*)"$/, '$1') }
    int wrapper = normalized.indexOf(commandLine.commandName)
    def shellOptions = ['verbose', 'stacktrace', 'offline', 'plain-output', 'non-interactive',
                       'debug-fork', 'reloading', 'refresh-dependencies', 'version', 'v', 'help', 'h']
    for (String option : normalized.take(wrapper)) {
        if (option.startsWith('-') && !(option.startsWith('-D') && option.contains('='))) {
            String name = option.replaceFirst(/^--?/, '').split('=', 2)[0].trim()
            if (!(name in shellOptions)) {
                throw new IllegalArgumentException("Place --${name} after the delegated command name")
            }
        }
    }
    def delegated = raw.drop(wrapper + 1).findAll {
        !(it.startsWith('-D') && it.contains('='))
    }
    // runCommand tokenizes -Pargs again. Quote each token, switching to double
    // quotes for literal apostrophes (the tokenizer does not use backslash escapes).
    def encoded = delegated.collect { "'" + it.replace("'", "'\"'\"'") + "'" }.join(' ')
    def arguments = ["-Pargs=${encoded}"]
    commandLine.systemProperties.each { key, value ->
        arguments << "-D${key}=$value".toString()
    }

    gradle."runCommand"(*arguments)

} catch (Throwable e) {
    console.error "Failed to execute a command", e
    return false
}
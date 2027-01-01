description("Executes Grails commands") {
    usage "grails run-command"
    argument name: "Command Name", description: "The name of the command to be executed"
}
try {

    def raw = commandLine.rawArguments.toList()
    def delegated = raw.drop(raw.indexOf(commandLine.commandName) + 1).findAll {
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
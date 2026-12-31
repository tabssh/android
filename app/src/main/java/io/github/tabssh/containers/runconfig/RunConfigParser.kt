package io.github.tabssh.containers.runconfig

import io.github.tabssh.R
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.isFalsey
import io.github.tabssh.utils.isTruthy
import io.github.tabssh.utils.uiText
import java.io.StringReader
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.error.MarkedYAMLException
import org.yaml.snakeyaml.error.YAMLException
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.SequenceNode
import org.yaml.snakeyaml.nodes.Tag

/**
 * Strict parser for single-container `run.yml` files → [RunConfig].
 *
 * Built on SnakeYAML's compose API (node graph, not object construction) so
 * every diagnostic can cite the 1-based source line of the offending node.
 * Parsing is strict:
 *  - `image` is required; every other key is optional.
 *  - Unknown keys are rejected with a message pointing at the `extra_args`
 *    escape hatch instead of being silently dropped.
 *  - Duplicate keys are rejected.
 *  - Each key's value shape is validated (scalar vs list vs map).
 *
 * `command` accepts either a YAML list (one argv token per element — the
 * only form that preserves embedded whitespace exactly) or a single string,
 * which is split shell-style (whitespace-separated, single/double quotes
 * honored, no variable expansion).
 */
object RunConfigParser {

    // YAML keys of the run.yml schema, in canonical file order. The writer
    // emits this order; the parser accepts any order.
    internal val SCHEMA_KEYS = listOf(
        "image", "name", "restart", "ports", "volumes", "env", "network",
        "command", "labels", "user", "workdir", "hostname", "privileged",
        "cap_add", "cap_drop", "devices", "tmpfs", "extra_args"
    )

    /**
     * Parse [text] (the contents of a `run.yml`) into a [RunConfig].
     *
     * @throws RunConfigException on any syntax or schema violation, with the
     *   source line woven into the message where known.
     */
    fun parse(text: String, strings: UiTextResolver): RunConfig {
        val root = composeRoot(text, strings)
        var image: String? = null
        var name: String? = null
        var restart: String? = null
        var ports: List<String> = emptyList()
        var volumes: List<String> = emptyList()
        var env: Map<String, String> = emptyMap()
        var network: String? = null
        var command: List<String> = emptyList()
        var labels: Map<String, String> = emptyMap()
        var user: String? = null
        var workdir: String? = null
        var hostname: String? = null
        var privileged = false
        var capAdd: List<String> = emptyList()
        var capDrop: List<String> = emptyList()
        var devices: List<String> = emptyList()
        var tmpfs: List<String> = emptyList()
        var extraArgs: List<String> = emptyList()

        val seen = HashSet<String>()
        for (tuple in root.value) {
            val keyNode = tuple.keyNode
            if (keyNode !is ScalarNode) {
                fail(strings.uiText(R.string.err_ct_yml_plain_keys), keyNode, strings)
            }
            val key = keyNode.value
            if (!seen.add(key)) {
                fail(strings.uiText(R.string.err_ct_yml_duplicate_key, key), keyNode, strings, key)
            }
            val value = tuple.valueNode
            // A key present with an explicit null value (`ports:` with
            // nothing after it) is treated as absent.
            if (value is ScalarNode && value.tag == Tag.NULL) continue
            when (key) {
                "image" -> image = scalar(value, key, strings)

                "name" -> name = scalar(value, key, strings)

                "restart" -> restart = scalar(value, key, strings)

                "ports" -> ports = stringList(value, key, strings)

                "volumes" -> volumes = stringList(value, key, strings)

                "env" -> env = stringMap(value, key, strings)

                "network" -> network = scalar(value, key, strings)

                "command" -> command = commandValue(value, strings)

                "labels" -> labels = stringMap(value, key, strings)

                "user" -> user = scalar(value, key, strings)

                "workdir" -> workdir = scalar(value, key, strings)

                "hostname" -> hostname = scalar(value, key, strings)

                "privileged" -> privileged = boolean(value, key, strings)

                "cap_add" -> capAdd = stringList(value, key, strings)

                "cap_drop" -> capDrop = stringList(value, key, strings)

                "devices" -> devices = stringList(value, key, strings)

                "tmpfs" -> tmpfs = stringList(value, key, strings)

                "extra_args" -> extraArgs = stringList(value, key, strings)

                else -> fail(
                    strings.uiText(R.string.err_ct_yml_unknown_key, key, SCHEMA_KEYS.joinToString(", ")),
                    keyNode,
                    strings,
                    key
                )
            }
        }

        val img = image
            ?: throw RunConfigException(
                strings.uiText(R.string.err_ct_yml_no_image),
                field = "image"
            )
        if (img.isBlank()) {
            throw RunConfigException(
                strings.uiText(R.string.err_ct_yml_empty_image),
                field = "image"
            )
        }
        return RunConfig(
            image = img,
            name = name,
            restart = restart,
            ports = ports,
            volumes = volumes,
            env = env,
            network = network,
            command = command,
            labels = labels,
            user = user,
            workdir = workdir,
            hostname = hostname,
            privileged = privileged,
            capAdd = capAdd,
            capDrop = capDrop,
            devices = devices,
            tmpfs = tmpfs,
            extraArgs = extraArgs
        )
    }

    /**
     * Split a `command:` string into argv tokens shell-style: whitespace
     * separates tokens; single and double quotes group; a backslash escapes
     * the next character outside single quotes. No expansion of any kind.
     */
    internal fun splitCommandString(raw: String, strings: UiTextResolver): List<String> {
        val tokens = ArrayList<String>()
        val current = StringBuilder()
        // Tracks whether the current token has begun, so `''` yields an
        // explicit empty token instead of being dropped.
        var started = false
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when {
                c == '\'' -> {
                    started = true
                    val end = raw.indexOf('\'', i + 1)
                    if (end < 0) {
                        throw RunConfigException(
                            strings.uiText(R.string.err_ct_yml_single_quote),
                            field = "command"
                        )
                    }
                    current.append(raw, i + 1, end)
                    i = end
                }

                c == '"' -> {
                    started = true
                    i++
                    var closed = false
                    while (i < raw.length) {
                        val d = raw[i]
                        if (d == '\\' && i + 1 < raw.length) {
                            current.append(raw[i + 1])
                            i++
                        } else if (d == '"') {
                            closed = true
                            break
                        } else {
                            current.append(d)
                        }
                        i++
                    }
                    if (!closed) {
                        throw RunConfigException(
                            strings.uiText(R.string.err_ct_yml_double_quote),
                            field = "command"
                        )
                    }
                }

                c == '\\' && i + 1 < raw.length -> {
                    started = true
                    current.append(raw[i + 1])
                    i++
                }

                c.isWhitespace() -> {
                    if (started) {
                        tokens.add(current.toString())
                        current.setLength(0)
                        started = false
                    }
                }

                else -> {
                    started = true
                    current.append(c)
                }
            }
            i++
        }
        if (started) tokens.add(current.toString())
        return tokens
    }

    // ── Node helpers ─────────────────────────────────────────────────────────

    private fun composeRoot(text: String, strings: UiTextResolver): MappingNode {
        val root: Node? = try {
            Yaml().compose(StringReader(text))
        } catch (e: MarkedYAMLException) {
            val line = e.problemMark?.line?.plus(1)
            throw RunConfigException(
                located(line, strings.uiText(R.string.err_ct_yml_invalid_detail, e.problem), strings),
                line = line,
                cause = e
            )
        } catch (e: YAMLException) {
            throw RunConfigException(strings.uiText(R.string.err_ct_yml_invalid, e.message), cause = e)
        }
        if (root == null) {
            throw RunConfigException(strings.uiText(R.string.err_ct_yml_empty))
        }
        if (root !is MappingNode) {
            fail(strings.uiText(R.string.err_ct_yml_top_mapping), root, strings)
        }
        return root
    }

    private fun scalar(node: Node, field: String, strings: UiTextResolver): String {
        if (node !is ScalarNode || node.tag == Tag.NULL) {
            fail(strings.uiText(R.string.err_ct_yml_single_string, field), node, strings, field)
        }
        return node.value
    }

    private fun stringList(node: Node, field: String, strings: UiTextResolver): List<String> {
        if (node !is SequenceNode) {
            fail(strings.uiText(R.string.err_ct_yml_string_list, field), node, strings, field)
        }
        return node.value.map { item ->
            if (item !is ScalarNode || item.tag == Tag.NULL) {
                fail(strings.uiText(R.string.err_ct_yml_plain_entries, field), item, strings, field)
            }
            item.value
        }
    }

    private fun stringMap(node: Node, field: String, strings: UiTextResolver): Map<String, String> {
        if (node !is MappingNode) {
            fail(strings.uiText(R.string.err_ct_yml_key_value, field), node, strings, field)
        }
        val out = LinkedHashMap<String, String>()
        for (tuple in node.value) {
            val k = tuple.keyNode
            if (k !is ScalarNode) {
                fail(strings.uiText(R.string.err_ct_yml_plain_map_keys, field), k, strings, field)
            }
            val v = tuple.valueNode
            if (v !is ScalarNode) {
                fail(strings.uiText(R.string.err_ct_yml_member_string, field, k.value), v, strings, field)
            }
            // An explicit null value ("KEY:") becomes the empty string, which
            // `docker run -e KEY=` also treats as set-but-empty.
            out[k.value] = if (v.tag == Tag.NULL) "" else v.value
        }
        return out
    }

    private fun boolean(node: Node, field: String, strings: UiTextResolver): Boolean {
        if (node is ScalarNode && node.tag == Tag.BOOL) {
            if (node.value.isTruthy()) return true
            if (node.value.isFalsey()) return false
        }
        fail(strings.uiText(R.string.err_ct_yml_boolean, field), node, strings, field)
    }

    private fun commandValue(node: Node, strings: UiTextResolver): List<String> = when (node) {
        is SequenceNode -> stringList(node, "command", strings)
        is ScalarNode -> splitCommandString(node.value, strings)
        else -> fail(strings.uiText(R.string.err_ct_yml_command), node, strings, "command")
    }

    private fun located(line: Int?, message: String, strings: UiTextResolver): String {
        if (line == null) return strings.uiText(R.string.err_cloud_help_run_yml, message)
        return strings.uiText(R.string.err_cloud_help_run_yml_line, line, message)
    }

    // Throws a RunConfigException citing the node's 1-based source line.
    // Declared to return Nothing so call sites can use it in expressions.
    private fun fail(message: String, node: Node, strings: UiTextResolver, field: String? = null): Nothing {
        val line = node.startMark?.line?.plus(1)
        throw RunConfigException(
            located(line, message, strings),
            line = line,
            field = field
        )
    }
}

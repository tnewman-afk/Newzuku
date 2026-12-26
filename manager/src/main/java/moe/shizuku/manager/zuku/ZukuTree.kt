package moe.shizuku.manager.zuku

/**
 * Changing a list of steps that may hold lists of steps.
 *
 * A place in it is a path: the position in the outer list, then 0 for "then" or 1 for "else" and
 * the position in there, and so on. `[2, 1, 0]` is the first step of the else of the third step.
 */
object ZukuTree {

    /** One row of the list as it is shown: a step, or the place where one can be added. */
    data class Row(val path: List<Int>, val depth: Int, val step: ZukuStep?, val branch: Int = 0)

    fun rows(steps: List<ZukuStep>, prefix: List<Int> = emptyList(), depth: Int = 0): List<Row> =
        steps.flatMapIndexed { index, step ->
            val path = prefix + index
            val inside = if (ZukuCatalog.step(step.type)?.container != true) emptyList() else {
                val branches = if (step.type == "if") 2 else 1
                (0 until branches).flatMap { branch ->
                    val list = if (branch == 0) step.then else step.otherwise
                    rows(list, path + branch, depth + 1) + Row(path + branch + list.size, depth + 1, null, branch)
                }
            }
            listOf(Row(path, depth, step)) + inside
        }

    /** The list that [path] is in, changed by [change], in a copy of [steps]. */
    private fun within(steps: List<ZukuStep>, path: List<Int>, change: (List<ZukuStep>, Int) -> List<ZukuStep>): List<ZukuStep> {
        if (path.size == 1) return change(steps, path[0])
        return steps.mapIndexed { index, step ->
            when {
                index != path[0] -> step
                path[1] == 0 -> step.copy(then = within(step.then, path.drop(2), change))
                else -> step.copy(otherwise = within(step.otherwise, path.drop(2), change))
            }
        }
    }

    fun replace(steps: List<ZukuStep>, path: List<Int>, step: ZukuStep) = within(steps, path) { list, at ->
        list.mapIndexed { index, it -> if (index == at) step else it }
    }

    fun insert(steps: List<ZukuStep>, path: List<Int>, step: ZukuStep) = within(steps, path) { list, at ->
        list.take(at) + step + list.drop(at)
    }

    fun remove(steps: List<ZukuStep>, path: List<Int>) = within(steps, path) { list, at ->
        list.filterIndexed { index, _ -> index != at }
    }

    /** One place up with -1 and one place down with 1, within its own list. */
    fun move(steps: List<ZukuStep>, path: List<Int>, by: Int) = within(steps, path) { list, at ->
        val to = at + by
        if (to !in list.indices) list else list.toMutableList().apply { add(to, removeAt(at)) }
    }
}

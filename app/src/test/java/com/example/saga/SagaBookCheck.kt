package com.example.saga

private fun Choice.outcomes() = listOfNotNull(result, triumph, cost, setback)

/** Problems that would break play. Empty = the book can be played. */
internal fun SagaContent.validate(book: SagaBook): List<String> {
    val errors = mutableListOf<String>()
    fun check(ok: Boolean, message: () -> String) { if (!ok) errors += message() }

    val ids = book.scenes.map { it.id }
    check(ids.size == ids.toSet().size) { "duplicate scene ids: ${ids.groupBy { it }.filter { it.value.size > 1 }.keys}" }
    val referenced = book.prologue + book.road + listOf(book.comeback, book.welcomeBack, book.roadGoesOn) +
        book.scenes.mapNotNull { it.otherwise }
    referenced.forEach { check(book.scene(it) != null) { "missing scene '$it'" } }
    (ids.toSet() - referenced.toSet()).forEach { errors += "scene '$it' is never played" }

    val classIds = book.classes.map { it.id }.toSet()
    val itemIds = book.items.map { it.id }.toSet()
    fun checkCondition(where: String, c: Condition?) {
        if (c == null) return
        c.cls?.let { check(it in classIds) { "$where: unknown class $it" } }
        c.item?.let { check(it in itemIds) { "$where: unknown item $it" } }
        c.virtue?.let { check(Virtue.of(it) != null) { "$where: unknown virtue $it" } }
    }
    book.scenes.forEach { s ->
        check(s.title.isNotBlank() && s.text.isNotBlank()) { "${s.id}: empty title or text" }
        check(s.picture == null || !s.pictureAlt.isNullOrBlank()) { "${s.id}: picture without description" }
        checkCondition(s.id, s.requires)
        check((s.requires == null) == (s.otherwise == null)) { "${s.id}: 'requires' and 'otherwise' go together" }
        s.otherwise?.let { alt -> check(book.scene(alt)?.requires == null) { "${s.id}: the stand-in scene must be open to all" } }
        check(s.choices.isNotEmpty()) { "${s.id}: no choices" }
        check(s.choices.map { it.id }.toSet().size == s.choices.size) { "${s.id}: duplicate choice ids" }
        check(s.choices.any { it.requires == null }) { "${s.id}: every choice can be locked" }
        s.choices.forEach { c ->
            val where = "${s.id}/${c.id}"
            checkCondition(where, c.requires)
            check(c.requires == null || !c.lockedHint.isNullOrBlank()) { "$where: locked choice without a hint" }
            if (c.roll == null) {
                check(c.result != null && c.triumph == null && c.cost == null && c.setback == null) {
                    "$where: a choice without a roll needs exactly 'result'"
                }
            } else {
                check(Virtue.of(c.roll.virtue) != null) { "$where: unknown virtue ${c.roll.virtue}" }
                check(c.roll.target in SagaEngine.TARGETS) { "$where: target ${c.roll.target}" }
                check(c.result == null && c.triumph != null && c.cost != null && c.setback != null) {
                    "$where: a roll needs triumph, cost and setback"
                }
            }
            c.outcomes().forEach { o ->
                check(o.text.isNotBlank()) { "$where: empty result text" }
                o.items.forEach { check(it in itemIds) { "$where: unknown item $it" } }
            }
        }
    }
    check(book.shades.map { it.stage }.toSet().size == book.shades.size) { "two shades in one stage" }
    book.shades.forEach { s ->
        check(book.stages.any { it.number == s.stage }) { "shade of unknown stage ${s.stage}" }
        check(s.name.isNotBlank() && s.arrives.isNotBlank() && s.falls.isNotBlank()) { "shade ${s.stage}: empty text" }
        check(s.picture == null || !s.pictureAlt.isNullOrBlank()) { "shade ${s.stage}: picture without description" }
    }
    check(book.finds.map { it.id }.toSet().size == book.finds.size) { "duplicate find ids" }
    book.finds.forEach { check(it.text.isNotBlank()) { "find ${it.id}: empty text" } }
    check(book.prologue.isNotEmpty()) { "no prologue" }
    check(book.road.isNotEmpty()) { "no stages" }
    Virtue.entries.forEach { v -> check(book.classes.count { it.virtue == v.id } == 1) { "need one class for ${v.id}" } }
    return errors
}

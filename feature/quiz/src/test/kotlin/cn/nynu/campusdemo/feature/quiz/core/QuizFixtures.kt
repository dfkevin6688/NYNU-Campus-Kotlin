package cn.nynu.campusdemo.feature.quiz.core

/** 合成题库夹具：不依赖真实题库或网络。 */
object QuizFixtures {
    const val COURSE_A = "1001"
    const val COURSE_B = "1002"

    fun single(id: String, stem: String, answer: String = "A", explanation: String = "", chapter: String = "第一章") =
        QuizQuestion(COURSE_A, id, QuizType.Single, chapter, 1, stem,
            listOf(QuizOption("A", "选项甲"), QuizOption("B", "选项乙"), QuizOption("C", "选项丙"), QuizOption("D", "选项丁")),
            setOf(answer), emptyList(), answer, explanation, "")

    fun multiple(id: String, stem: String, answer: String = "AB") =
        QuizQuestion(COURSE_A, id, QuizType.Multiple, "第二章", 1, stem,
            listOf(QuizOption("A", "甲"), QuizOption("B", "乙"), QuizOption("C", "丙"), QuizOption("D", "丁")),
            answer.map { it.toString() }.toSet(), emptyList(), answer, "", "")

    fun judgment(id: String, stem: String, answer: String = "对") =
        QuizQuestion(COURSE_A, id, QuizType.Judgment, "第三章", 1, stem,
            listOf(QuizOption("A", "正确"), QuizOption("B", "错误")),
            setOf(if (answer == "对") "A" else "B"), emptyList(), answer, "", "")

    fun fill(id: String, stem: String, vararg accepted: String) =
        QuizQuestion(COURSE_A, id, QuizType.Fill, "第四章", 1, stem, emptyList(), emptySet(),
            listOf(accepted.toList()), accepted.joinToString(" / "), "", "")

    fun courseAQuestions(): List<QuizQuestion> = listOf(
        single("A-001", "中国特色社会主义进入新时代，意味着科学社会主义焕发强大生机活力。", "B", "出处：教材绪论"),
        multiple("A-002", "下列属于中国特色社会主义事业总体布局的有？", "ABC"),
        judgment("A-003", "中国特色社会主义进入新时代是我国发展新的历史方位。", "对"),
        fill("A-004", "（）是中国特色社会主义最本质的特征。", "中国共产党领导"),
        single("A-005", "坚持以人民为中心的发展思想，把（）作为发展的出发点和落脚点。", "D"),
        fill("A-006", "（）是法治的生命线，是司法活动最高的价值追求。", "公正", "公平正义"),
    )

    fun courseBQuestions(): List<QuizQuestion> = listOf(
        QuizQuestion(COURSE_B, "B-001", QuizType.Single, "导言", 1, "中国特色社会主义进入新时代是历史方位。",
            listOf(QuizOption("A", "甲"), QuizOption("B", "乙")), setOf("A"), emptyList(), "A", "", ""),
        QuizQuestion(COURSE_B, "B-002", QuizType.Judgment, "导言", 1, "中国特色社会主义最本质的特征是党的领导。",
            listOf(QuizOption("A", "正确"), QuizOption("B", "错误")), setOf("A"), emptyList(), "对", "", ""),
    )

    fun courseInfoA(counts: Map<QuizType, Int> = mapOf(QuizType.Single to 2, QuizType.Multiple to 1,
        QuizType.Judgment to 1, QuizType.Fill to 2)) = QuizCourseInfo(COURSE_A, "思想道德与法治", "思修", 1, counts)

    fun manifest() = QuizManifest("test-1", listOf(
        courseInfoA(),
        QuizCourseInfo(COURSE_B, "中国近现代史纲要", "近代史", 2,
            mapOf(QuizType.Single to 1, QuizType.Multiple to 0, QuizType.Judgment to 1, QuizType.Fill to 0)),
    ))

    fun source(questionsA: List<QuizQuestion> = courseAQuestions()) = QuizMemorySource(
        manifest(), mapOf(COURSE_A to questionsA, COURSE_B to courseBQuestions()))

    fun packJson(courseId: String = COURSE_A): String = """
        {"schemaVersion":1,"courseId":"$courseId","questions":[
          {"id":"A-001","type":"single","chapter":"绪论","no":1,"stem":"中国特色社会主义进入新时代。",
           "options":[["A","空想主义"],["B","科学社会主义"],["C","自由主义"],["D","实用主义"]],
           "answer":"B","blanks":null,"explanation":"","note":""},
          {"id":"A-1021","type":"multiple","chapter":"第十章","no":32,"stem":"单选题变体。",
           "options":[["A","扩内需"],["B","去库存"],["C","去杠杆"],["D","降成本"]],
           "answer":"A","blanks":null,"explanation":"","note":"源页面归类为多选"},
          {"id":"A-0164","type":"single","chapter":"第一章","no":1,"stem":"仅两个选项的单选题。",
           "options":[["A","正确"],["B","错误"]],"answer":"A","blanks":null,"explanation":"","note":""},
          {"id":"A-0032","type":"judgment","chapter":"绪论","no":1,"stem":"判断一句。",
           "options":[["A","正确"],["B","错误"]],"answer":"错","blanks":null,"explanation":"","note":""},
          {"id":"A-0479","type":"fill","chapter":"第三章","no":5,"stem":"“（）”是伟大创举。",
           "options":null,"answer":"一国两制 / 一个国家，两种制度",
           "blanks":[["一国两制","一个国家，两种制度"]],"explanation":"","note":""}
        ]}
    """.trimIndent()
}

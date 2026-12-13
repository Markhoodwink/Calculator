package com.example.calculator

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Targeted regression test suite verifying fixes for math, parser, converter,
 * graph compiler, OCR tokenizer, 3D geometry, history formatting, and update checker bugs.
 */
class BugFixRegressionTest {

    // ── 1. CasEngine ──────────────────────────────────────────────────────────

    @Test
    fun testAbsAndModulusInSimplify() {
        val engine = CasEngine()
        assertEquals("5", engine.evaluateFull("|-5|").displayFormula)
        assertEquals("5", engine.evaluateFull("abs(-5)").displayFormula)
        assertEquals("7", engine.evaluateFull("|3 - 10|").displayFormula)
        assertEquals("3/2", engine.evaluateFull("|-3/2|").displayFormula)
        assertEquals("3", engine.evaluateFull("||-4| - 7|").displayFormula)
        // Unicode minus inside nested modulus bars
        assertEquals("2", engine.evaluateFull("|2 − |3 − 7||").displayFormula)
    }

    @Test
    fun testSuperscriptCubeParsing() {
        val engine = CasEngine()
        assertEquals("8", engine.evaluateFull("2³").displayFormula)
        assertEquals("28", engine.evaluateFull("3³ + 1").displayFormula)
        val solved = engine.isolateVariableFull("x³ = 8", "x")
        assertTrue("Expected x = 2, got: ${solved.displayFormula}", solved.displayFormula.contains("2"))
    }

    @Test
    fun testScientificNotationAndReservedConstants() {
        val engine = CasEngine()
        val rSmall = engine.evaluateFull("1e-5")
        assertEquals(1e-5, rSmall.exactFraction!!.toDouble(), 1e-12)

        val rPos = engine.evaluateFull("1.5e+4")
        assertEquals("15000", rPos.displayFormula)

        val rLarge = engine.evaluateFull("1.000000e12")
        assertTrue(
            "Expected 1 · 10¹² or 1000000000000, got: ${rLarge.displayFormula}",
            rLarge.displayFormula.contains("10¹²") || rLarge.displayFormula == "1000000000000"
        )

        val rTiny = engine.evaluateFull("1e-25")
        assertNotEquals("0", rTiny.displayFormula)
        assertTrue("Expected 10⁻²⁵, got: ${rTiny.displayFormula}", rTiny.displayFormula.contains("10⁻²⁵"))

        // Euler's e with spaces around '+' must NOT be mistaken for scientific notation
        val rEuler = engine.evaluateFull("2e + 3")
        val eulerVal = rEuler.exactFraction?.toDouble() ?: rEuler.displayFormula.toDouble()
        assertEquals(2.0 * Math.E + 3.0, eulerVal, 1e-6)

        // eps0 and mu0 must not be split into eps*0 / mu*0
        val rEps = engine.evaluateFull("eps0")
        assertTrue("Expected 8.85 · 10⁻¹², got: ${rEps.displayFormula}", rEps.displayFormula.contains("8.85"))
        val rMu = engine.evaluateFull("mu0")
        assertTrue("Expected 1.26 · 10⁻⁶, got: ${rMu.displayFormula}", rMu.displayFormula.contains("1.26"))
    }

    @Test
    fun testPhysicalConstantDoesNotZeroOutFreeVariables() {
        val engine = CasEngine()
        val resPiX = engine.evaluateFull("π + x")
        assertTrue("Expected variable x preserved, got: ${resPiX.displayFormula}", resPiX.displayFormula.contains("x"))

        val resExpX = engine.evaluateFull("e^x")
        assertTrue("Expected variable x preserved, got: ${resExpX.displayFormula}", resExpX.displayFormula.contains("x"))
    }

    @Test
    fun testSqrtSquareSimplifiesToAbs() {
        val engine = CasEngine()
        val ast = CasEngine.Parser("√(x^2)").parse()
        val simplified = engine.simplify(ast)
        assertTrue("Expected Node.Func(abs, x), got: $simplified", simplified is CasEngine.Node.Func && simplified.fn == "abs")
        assertEquals(5.0, engine.evalNodeAtVar(simplified, "x", -5.0), 1e-9)
    }

    @Test
    fun testMulToExprStringNoDoubleParens() {
        val node = CasEngine.Node.Mul(
            CasEngine.Node.Num(CasEngine.Fraction(2)),
            CasEngine.Node.Add(CasEngine.Node.Variable("x"), CasEngine.Node.Num(CasEngine.Fraction(1)))
        )
        assertEquals("2(x + 1)", node.toExprString())
    }

    @Test
    fun testCollectVarsIncludesCombinatorics() {
        val ast = CasEngine.Parser("comb(n, 2)").parse()
        assertTrue(ast.collectVars().contains("n"))
    }

    @Test
    fun testIsolateVariableEdgeCases() {
        val engine = CasEngine().apply { isDegreeMode = true }
        // Constant trig sin(30) must NOT be hijacked into TrigSolverEngine
        val rConstTrig = engine.isolateVariableFull("x + sin(30) = 5", "x")
        assertEquals("x = 9/2", rConstTrig.displayFormula)

        // Non-x variable log ODZ check must reject extraneous root y = 3/2 (since 1 - 3/2 < 0)
        val rNonXOdz = engine.isolateVariableFull("ln(y - 2) = ln(1 - y)", "y")
        assertTrue(
            "Expected no real roots for non-x ODZ violation, got: ${rNonXOdz.displayFormula}",
            rNonXOdz.displayFormula.contains("Нет", ignoreCase = true)
        )

        // Explicit target variable 'c' must solve for c = 3, not substitute speed of light 3e8
        val rTargetC = engine.isolateVariableFull("2c + 4 = 10", "c")
        assertEquals("c = 3", rTargetC.displayFormula)
    }

    @Test
    fun testParseCellToFractionValidationAndAnsPreservation() {
        val engine = CasEngine()
        engine.lastAnswer = "42"
        assertEquals(CasEngine.Fraction(5), engine.parseCellToFraction("2 + 3"))
        assertEquals("42", engine.lastAnswer)

        var threwOnAlpha = false
        try {
            engine.parseCellToFraction("abc")
        } catch (_: IllegalArgumentException) {
            threwOnAlpha = true
        }
        assertTrue("Invalid cell 'abc' must throw IllegalArgumentException", threwOnAlpha)

        var threwOnDivZero = false
        try {
            engine.parseCellToFraction("1/0")
        } catch (_: ArithmeticException) {
            threwOnDivZero = true
        }
        assertTrue("Invalid cell '1/0' must throw ArithmeticException", threwOnDivZero)
    }

    @Test
    fun testDeeplyNestedParensGuardAgainstStackOverflow() {
        val deep = "(".repeat(200) + "1" + ")".repeat(200)
        var threw = false
        try {
            CasEngine.Parser(deep).parse()
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Deeply nested expression must fail cleanly with IllegalArgumentException", threw)
    }

    // ── 2. TrigSolverEngine ───────────────────────────────────────────────────

    @Test
    fun testTrigUnicodePowersNotDropped() {
        val resSin2 = TrigSolverEngine.solve("sin²(x) = 1/2")
        assertNull("Unexpected error: ${resSin2.errorMessage}", resSin2.errorMessage)
        assertTrue("Expected solutions for sin²(x) = 1/2", resSin2.generalSolutions.isNotEmpty())
        val allBaseRoots = resSin2.generalSolutions.flatMap { it.seriesList }.map { it.baseAngleRad }
        // Solutions must satisfy sin²(x) = 0.5, NOT sin(x) = 0.5 (π/6)
        assertTrue(
            "Expected root near π/4, got: $allBaseRoots",
            allBaseRoots.any { abs(kotlin.math.sin(it) * kotlin.math.sin(it) - 0.5) < 1e-4 }
        )
        assertFalse(
            "Must NOT solve sin(x) = 1/2 (π/6)",
            allBaseRoots.any { abs(it - PI / 6.0) < 1e-3 }
        )
    }

    @Test
    fun testTrigSolverPreservesCallerDegreeMode() {
        val engine = CasEngine().apply { isDegreeMode = true }
        val res = TrigSolverEngine.solve("sin(x) = 1/2", casEngine = engine)
        assertTrue(res.generalSolutions.isNotEmpty())
        assertTrue("TrigSolverEngine must restore casEngine.isDegreeMode", engine.isDegreeMode)
    }

    // ── 3. InequalitySolverEngine ─────────────────────────────────────────────

    @Test
    fun testWideIntervalInequalityDoesNotHang() {
        val startMs = System.currentTimeMillis()
        val res = InequalitySolverEngine.solve("(x - 1000000)*(x + 1000000) < 0")
        val elapsedMs = System.currentTimeMillis() - startMs
        assertNull("Unexpected error: ${res.errorMessage}", res.errorMessage)
        assertTrue("Wide interval solve took too long: ${elapsedMs}ms", elapsedMs < 3000L)
        assertTrue("Expected non-empty intervals", res.intervals.isNotEmpty())
    }

    // ── 4. EquationSystemSolver ───────────────────────────────────────────────

    @Test
    fun testSystemSolverAllowsVariableCAndRejectsFalseLinearity() {
        val solver = EquationSystemSolver()
        val resABC = solver.solve(
            listOf(
                "a + b + c = 6",
                "a - b + c = 2",
                "2*a + b - c = 1"
            )
        )
        assertTrue("Expected UniqueSolution for (a,b,c), got: $resABC", resABC is LinearSystemResult.UniqueSolution)
        val sol = resABC as LinearSystemResult.UniqueSolution
        assertEquals(listOf(CasEngine.Fraction(1), CasEngine.Fraction(2), CasEngine.Fraction(3)), sol.values)

        // Degree-4 polynomial vanishing at 0, 1, 2, -1 must NOT be misclassified as linear y = 0
        val resNonlin2 = solver.solve(
            listOf(
                "x*(x - 1)*(x - 2)*(x + 1) + y = 0",
                "x - y = 3"
            )
        )
        if (resNonlin2 is LinearSystemResult.UniqueSolution) {
            // Must NOT return the bogus linear solution (3, 0)
            val yVal = resNonlin2.values.getOrNull(1)?.toDouble()
            assertNotEquals(0.0, yVal ?: 1.0, 1e-6)
        }
    }

    // ── 5. Section3DEngine ────────────────────────────────────────────────────

    @Test
    fun testCoplanarFacePlaneRejectedAsCrossSection() {
        val cube = Section3DEngine.getPolyhedron("cube")!!
        // Bottom face vertices A (0), B (1), C (2) lie in the same face z = -0.5
        val res = Section3DEngine.computeCrossSection(cube, cube.vertices[0], cube.vertices[1], cube.vertices[2])
        assertFalse("Plane coinciding with a polyhedron face must NOT be a valid interior cross-section", res.isValid)
        assertNotNull(res.errorMessage)
    }

    // ── 6. UnitConverterEngine ────────────────────────────────────────────────

    @Test
    fun testUnitConverterBaseAndScientificFormatting() {
        val converter = UnitConverterEngine()
        // Long fractional input must not DoS/OOM
        val longFrac = "0." + "1".repeat(500)
        val conv = converter.convertBase(longFrac, 10, 2)
        assertTrue(conv.startsWith("0."))

        // Large double in numeral_systems must not crash on 1.0E7
        val list = converter.convertAll(1e7, "dec", "numeral_systems")
        val decItem = list.first { it.unit.id == "dec" }
        assertEquals("10000000", decItem.formattedValue)

        // formatValue must strip trailing zeros and round-trip cleanly into CasEngine
        val formatted = converter.formatValue(1e12)
        assertEquals("1e12", formatted)
        val casEval = CasEngine().evaluateFull(formatted)
        assertTrue("Expected 10¹² in CAS, got: ${casEval.displayFormula}", casEval.displayFormula.contains("10¹²"))
    }

    // ── 7. DesmosPlotCompiler ─────────────────────────────────────────────────

    @Test
    fun testDesmosPlotCompilerFixes() {
        // Single-variable y expression without '=' must compile as ExplicitX
        val pY = DesmosPlotCompiler.compile("y^2 - 4")
        assertTrue("Expected ExplicitX for y^2 - 4, got: $pY", pY is CompiledPlot.ExplicitX)
        assertEquals(5.0, (pY as CompiledPlot.ExplicitX).fn(3.0), 1e-6)

        // Unparenthesized √x and √2
        val pSqrtX = DesmosPlotCompiler.compile("√x") as CompiledPlot.ExplicitY
        assertEquals(3.0, pSqrtX.fn(9.0), 1e-6)
        val pSqrt2 = DesmosPlotCompiler.compile("√2") as CompiledPlot.ExplicitY
        assertEquals(sqrt(2.0), pSqrt2.fn(0.0), 1e-6)

        // Nested absolute values ||x| - 1|
        val pNestedAbs = DesmosPlotCompiler.compile("||x| - 1|") as? CompiledPlot.ExplicitY
        assertNotNull("Nested abs ||x| - 1| failed to compile", pNestedAbs)
        assertEquals(1.0, pNestedAbs!!.fn(0.0), 1e-6)
        assertEquals(2.0, pNestedAbs.fn(-3.0), 1e-6)

        // tg, cot, ctg must evaluate to finite values, not NaN
        val pCtg = DesmosPlotCompiler.compile("y = ctg(x)") as CompiledPlot.ExplicitY
        assertEquals(1.0, pCtg.fn(PI / 4.0), 1e-6)
        val pTg = DesmosPlotCompiler.compile("y = tg(x)") as CompiledPlot.ExplicitY
        assertEquals(1.0, pTg.fn(PI / 4.0), 1e-6)

        // f(x) = 2*x + 1 must NOT produce bogus 'f' parameter
        assertEquals(emptySet<String>(), DesmosPlotCompiler.extractParameters("f(x) = 2*x + 1"))
    }

    // ── 8. LatexToCasConverter & BpeLatexTokenizer ────────────────────────────

    @Test
    fun testLatexConverterAndTokenizerFixes() {
        val rBig = LatexToCasConverter.convert("""\bigl(x + 1\bigr) = 0""")
        assertFalse("Stray l/r found in: ${rBig.casExpression}", rBig.casExpression.contains("l") || rBig.casExpression.contains("r"))

        val rLeftDot = LatexToCasConverter.convert("""\left| x \right.""")
        assertFalse("Stray dot found in: ${rLeftDot.casExpression}", rLeftDot.casExpression.contains("."))

        val rNestedMod = LatexToCasConverter.convert("||x| - 1|")
        assertFalse("Stray * in nested modulus: ${rNestedMod.casExpression}", rNestedMod.casExpression.contains("*"))

        val rFracXY = LatexToCasConverter.convert("""\frac xy""")
        assertEquals("((x)/(y))", rFracXY.casExpression)

        val rNegExp = LatexToCasConverter.convert("2^-x")
        assertEquals("2^(-x)", rNegExp.casExpression)

        val rSinDivCos = LatexToCasConverter.convert("""\sin x / \cos x""")
        assertEquals("sin(x)/cos(x)", rSinDivCos.casExpression)

        // BpeLatexTokenizer must NOT strip valid LaTeX root indices [3]
        val tok = BpeLatexTokenizer(mapOf(1 to "\\sqrt", 2 to "[3]", 3 to "{x}"), emptySet())
        assertEquals("\\sqrt[3]{x}", tok.decode(listOf(1, 2, 3), skipSpecialTokens = true))

        // PureJsonParser must not infinite-loop on malformed t/f/n tokens
        assertNotNull(PureJsonParser.parse("[tru]"))
        assertNotNull(PureJsonParser.parse("[fls]"))
        assertNotNull(PureJsonParser.parse("[nil]"))
    }

    // ── 9. HistoryBottomSheet & UpdateChecker ─────────────────────────────────

    @Test
    fun testHistoryDisplayFormattingFixes() {
        assertEquals("(x + 1)/(x - 1)", HistoryBottomSheet.formatExpressionForDisplay("((x + 1)/(x - 1))"))
        assertEquals("2^20", HistoryBottomSheet.formatExpressionForDisplay("2^20"))
        assertEquals("x^32", HistoryBottomSheet.formatExpressionForDisplay("x^32"))
        assertEquals("x² + x³", HistoryBottomSheet.formatExpressionForDisplay("x^2 + x^3"))
    }

    @Test
    fun testUpdateCheckerOutOfOrderReleases() {
        val json = """
            [
              {"tag_name": "v2.1.0", "draft": false, "prerelease": false, "html_url": "https://github.com/test/1", "body": "old", "assets": []},
              {"tag_name": "v2.3.0", "draft": false, "prerelease": false, "html_url": "https://github.com/test/2", "body": "new", "assets": []}
            ]
        """.trimIndent()
        val info = UpdateChecker.parseLatestAppRelease(json, "2.2.1")
        assertNotNull("Expected to find v2.3.0 even when listed after v2.1.0", info)
        assertEquals("2.3.0", info!!.versionName)
    }
}

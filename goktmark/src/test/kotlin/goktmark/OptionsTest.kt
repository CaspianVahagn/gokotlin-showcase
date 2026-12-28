// Port of options_test.go.
package goktmark

import go.testing.T
import goktmark.parser.parseDelimiterSimple
import goktmark.testutil.doTestCaseFile
import kotlin.test.Test

@Test
fun attributeAndAutoHeadingID(t: T) {
    val md = markdown {
        parser {
            attribute = true
            autoHeadingID = true
        }
    }
    doTestCaseFile(md.toStringFunc(), TESTDATA + "options-auto-heading-id.txt", t)
}

@Test
fun parseDelimiterSimpleOption(t: T) {
    val md = markdown {
        parser { parseDelimiterFunc = ::parseDelimiterSimple }
        html { unsafe = true }
    }
    doTestCaseFile(md.toStringFunc(), TESTDATA + "options-parse-delimiter-simple.txt", t)
}

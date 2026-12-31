package tw.local.lineai.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AgreementTest {
    private val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    private val original = "週六下午3點可以到府嗎？"

    private fun exchange(reply: String, proposal: String = original) = listOf(
        ChatLog.Line(today, true, proposal),
        ChatLog.Line(today, false, reply)
    )

    @Test fun sameClockAndBareYesConfirm() {
        for (reply in listOf("可以，週六下午3點", "可以，星期六下午三點", "可以")) {
            val lines = exchange(reply)
            assertEquals(reply, Agreement.Status.CONFIRMED, Agreement.status(lines, 0))
            assertNull(reply, Agreement.check("週六下午3點到府", lines, ""))
        }
    }

    @Test fun differentClockCannotConfirmOldSlot() {
        for (reply in listOf("可以，週六下午4點", "可以，週六下午四點", "可以，週六下午3點半", "可以，週六下午3:30", "可以，下午一點", "可以，4點")) {
            val lines = exchange(reply)
            assertEquals(reply, Agreement.Status.PROPOSED, Agreement.status(lines, 0))
            assertNotNull(reply, Agreement.check("週六下午3點到府", lines, ""))
            assertNotNull(reply, Agreement.check("週六下午4點到府", lines, ""))
        }
    }

    @Test fun changedDateAndUncertainReplyStayProposed() {
        for (reply in listOf("可以，週日下午3點", "我再看看")) {
            val lines = exchange(reply)
            assertEquals(reply, Agreement.Status.PROPOSED, Agreement.status(lines, 0))
            assertNotNull(reply, Agreement.check("週六下午3點到府", lines, ""))
        }
    }

    @Test fun laterCancellationInvalidatesConfirmedSlot() {
        val lines = exchange("可以") + listOf(
            ChatLog.Line(today, true, "謝謝"),
            ChatLog.Line(today, false, "取消預約")
        )
        assertEquals(Agreement.Status.CANCELLED, Agreement.status(lines, 0))
        assertNotNull(Agreement.check("週六下午3點到府", lines, ""))
    }

    @Test fun clockMinutesAndChangedPriceRemainConservative() {
        assertEquals(Agreement.Status.CONFIRMED,
            Agreement.status(exchange("可以，下午三點半", "下午3:30可以到府嗎？"), 0))
        assertEquals(Agreement.Status.PROPOSED,
            Agreement.status(exchange("可以，下午三點半", "下午3:15可以到府嗎？"), 0))
        assertEquals(Agreement.Status.PROPOSED,
            Agreement.status(exchange("可以，2000元", "報價1000元"), 0))
    }
}

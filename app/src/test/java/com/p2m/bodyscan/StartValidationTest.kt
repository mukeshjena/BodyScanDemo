package com.p2m.bodyscan

import com.p2m.bodyscan.ui.start.StartValidation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StartValidationTest {
    @Test fun heightAccepted() = assertEquals(172.5f, StartValidation.parseHeight(" 172,5 ")!!, 0.001f)
    @Test fun heightTooSmall() = assertNull(StartValidation.parseHeight("50"))
    @Test fun heightGarbage() = assertNull(StartValidation.parseHeight("abc"))
    @Test fun weightAccepted() = assertEquals(65f, StartValidation.parseWeight("65")!!, 0.001f)
    @Test fun weightTooBig() = assertNull(StartValidation.parseWeight("500"))
}

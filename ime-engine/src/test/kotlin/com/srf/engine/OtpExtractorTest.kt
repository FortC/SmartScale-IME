package com.srf.engine

import com.srf.engine.otp.OtpExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class OtpExtractorTest {

    @Test
    fun testStandardChineseSmsOtp() {
        val m1 = OtpExtractor.extractFromMessage("【微信】您的验证码为：482916，5分钟内有效，请勿泄露。")
        assertNotNull(m1)
        assertEquals("482916", m1!!.code)
        assertEquals("微信", m1.sender)

        val m2 = OtpExtractor.extractFromMessage("【顺丰速运】验证码8392（10分钟内有效），用于登录验证。")
        assertNotNull(m2)
        assertEquals("8392", m2!!.code)
        assertEquals("顺丰速运", m2.sender)
    }

    @Test
    fun testBankSmsDoesNotConfuseCardTailOrAmount() {
        // 典型高频坑：银行卡尾号 8848 和消费金额 128.00 在真正的动态密码 654321 之前
        val sms = "【招商银行】您尾号8848的信用卡正在消费128.00元，动态密码 654321，切勿告知他人。客服95555。"
        val m = OtpExtractor.extractFromMessage(sms)
        assertNotNull(m)
        assertEquals("654321", m!!.code)
        assertEquals("招商银行", m.sender)
    }

    @Test
    fun testCodeBeforeKeywordAndEnglishSms() {
        val m1 = OtpExtractor.extractFromMessage("【美团】59204 是您的登录验证码，10分钟内有效。")
        assertNotNull(m1)
        assertEquals("59204", m1!!.code)

        val m2 = OtpExtractor.extractFromMessage("Your Google verification code is 739201.")
        assertNotNull(m2)
        assertEquals("739201", m2!!.code)

        val m3 = OtpExtractor.extractFromMessage("【Steam】登录令牌：K9M4P，请勿分享给他人。")
        assertNotNull(m3)
        assertEquals("K9M4P", m3!!.code)
    }

    @Test
    fun testRejectNonOtpMessages() {
        // 普通账单、快递、会议通知不应误触发验证码填充
        assertNull(OtpExtractor.extractFromMessage("【招商银行】您尾号8848的账户收入5000.00元，余额12345.67元。"))
        assertNull(OtpExtractor.extractFromMessage("【顺丰】您的快递单号SF1234567890已派送，联系快递员13800138000"))
        assertNull(OtpExtractor.extractFromMessage("2026年11月28日会议通知，请14:30到305会议室"))
    }

    @Test
    fun testClipboardPureDigitsAndSms() {
        val c1 = OtpExtractor.extractFromClipboard(" 482916 ")
        assertNotNull(c1)
        assertEquals("482916", c1!!.code)

        // 年份不应误识别为剪贴板验证码
        assertNull(OtpExtractor.extractFromClipboard("2026"))

        val c2 = OtpExtractor.extractFromClipboard("【支付宝】校验码 918273，用于登录验证")
        assertNotNull(c2)
        assertEquals("918273", c2!!.code)
    }
}

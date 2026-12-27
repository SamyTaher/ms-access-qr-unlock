'====================================================================
' كود فورم تسجيل الدخول: frmLogin
' أنشئ فورم باسم frmLogin وضع عليه العناصر التالية بنفس الأسماء:
'   - imgQR            (Image control - Picture Type: Linked - Size Mode: Zoom)
'   - lblQRStatus      (Label - لعرض الحالة)
'   - lblCountdown     (Label - لعرض العداد التنازلي)
'   - btnRefreshQR     (Command Button - "تحديث الـ QR")
'   - btnOpenAdmin     (Command Button - "ربط موبايل جديد")
'   - txtUser          (Text Box - احتياطي لاسم المستخدم)
'   - txtPass          (Text Box - Input Mask: Password)
'   - btnPasswordLogin (Command Button - "دخول بالباسورد")
'====================================================================
Option Compare Database
Option Explicit

Private mCurrentSid As String
Private mQrActive As Boolean

Private Sub Form_Load()
    ' تفعيل شاشة الدخول بدون تجميد البرنامج
    Me.lblQRStatus.Caption = "جاري تجهيز كود QR..."
    Me.lblCountdown.Caption = ""
    RefreshLoginQR
End Sub

Private Sub RefreshLoginQR()
    Dim bmpPath As String
    Dim ttlSec As Long

    If modQRLogin.StartNewLoginQR(mCurrentSid, bmpPath, ttlSec, 60) Then
        ' تحميل صورة BMP مباشرة (يعمل في جميع إصدارات Access من 2007 إلى 365)
        Me.imgQR.Picture = bmpPath
        Me.lblQRStatus.Caption = "امسح الكود من تطبيق QR Unlock بالموبايل"
        Me.lblCountdown.Caption = "صالح لمدة " & ttlSec & " ثانية"
        mQrActive = True
        Me.TimerInterval = 1000   ' فحص كل ثانية
    Else
        mQrActive = False
        Me.TimerInterval = 5000   ' إعادة المحاولة كل 5 ثوانٍ
        Me.lblQRStatus.Caption = "تعذر الاتصال بخادم الربط (تأكد من تشغيل start_bridge.bat)"
        Me.lblCountdown.Caption = ""
    End If
End Sub

Private Sub Form_Timer()
    Dim status As String
    Dim username As String
    Dim deviceName As String
    Dim remainingSec As Long

    If Not mQrActive Or mCurrentSid = "" Then
        RefreshLoginQR
        Exit Sub
    End If

    If modQRLogin.CheckLoginQRStatus(mCurrentSid, status, username, deviceName, remainingSec) Then
        Select Case status
            Case "approved"
                Me.TimerInterval = 0
                mQrActive = False
                Me.lblQRStatus.Caption = "تم التحقق! جاري فتح البرنامج لـ " & username
                DoEvents
                modQRLogin.CompleteAccessLogin username, "QR", deviceName

            Case "expired", "not_found"
                Me.lblQRStatus.Caption = "انتهت صلاحية الكود — جاري توليد كود عشوائي جديد..."
                RefreshLoginQR

            Case "pending"
                Me.lblCountdown.Caption = "ينتهي خلال " & remainingSec & " ثانية"
        End Select
    Else
        Me.lblQRStatus.Caption = "انقطع الاتصال بخادم الربط المحلي..."
    End If
End Sub

Private Sub btnRefreshQR_Click()
    RefreshLoginQR
End Sub

Private Sub btnOpenAdmin_Click()
    modQRLogin.OpenBridgeAdminPage
End Sub

Private Sub btnPasswordLogin_Click()
    Dim u As String, p As String
    u = Trim$(Nz(Me.txtUser.Value, ""))
    p = Nz(Me.txtPass.Value, "")

    If u = "" Or p = "" Then
        MsgBox "من فضلك أدخل اسم المستخدم وكلمة المرور.", vbExclamation, "تنبيه"
        Exit Sub
    End If

    If modQRLogin.VerifyPasswordFallback(u, p) Then
        Me.TimerInterval = 0
        modQRLogin.CompleteAccessLogin u, "Password", "PC Keyboard"
    Else
        MsgBox "اسم المستخدم أو كلمة المرور غير صحيحة.", vbCritical, "خطأ في الدخول"
    End If
End Sub

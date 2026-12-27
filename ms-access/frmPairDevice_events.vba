'====================================================================
' كود فورم ربط موبايل جديد (اختياري للمدير): frmPairDevice
' العناصر المطلوبة على الفورم:
'   - txtPairUser    (Text Box - اسم المستخدم في Access مثل admin)
'   - txtPairLabel   (Text Box - وصف الهاتف مثل "موبايل أحمد")
'   - btnGenPairQR   (Command Button - "توليد كود الربط")
'   - imgPairQR      (Image control - Picture Type: Linked - Size Mode: Zoom)
'   - lblPairStatus  (Label)
'====================================================================
Option Compare Database
Option Explicit

Private mPairId As String

Private Sub btnGenPairQR_Click()
    Dim u As String, lbl As String
    Dim bmpPath As String, ttlSec As Long

    u = Trim$(Nz(Me.txtPairUser.Value, ""))
    lbl = Trim$(Nz(Me.txtPairLabel.Value, ""))

    If u = "" Then
        MsgBox "أدخل اسم المستخدم الذي تريد ربط الموبايل به.", vbExclamation, "تنبيه"
        Exit Sub
    End If

    If modQRLogin.StartNewPairQR(u, lbl, mPairId, bmpPath, ttlSec) Then
        Me.imgPairQR.Picture = bmpPath
        Me.lblPairStatus.Caption = "امسح كود الربط من تطبيق الأندرويد (" & ttlSec & " ثانية)"
        Me.TimerInterval = 1200
    Else
        MsgBox "تأكد من تشغيل start_bridge.bat قبل توليد كود الربط.", vbCritical, "خطأ"
    End If
End Sub

Private Sub Form_Timer()
    Dim status As String, devName As String, remSec As Long
    If mPairId = "" Then
        Me.TimerInterval = 0
        Exit Sub
    End If

    If modQRLogin.CheckPairQRStatus(mPairId, status, devName, remSec) Then
        Select Case status
            Case "paired"
                Me.TimerInterval = 0
                Me.lblPairStatus.Caption = "تم ربط الهاتف بنجاح: " & devName
                MsgBox "تم ربط الموبايل (" & devName & ") بنجاح!", vbInformation, "تم الربط"
                mPairId = ""
            Case "expired", "not_found"
                Me.TimerInterval = 0
                Me.lblPairStatus.Caption = "انتهت صلاحية كود الربط — اضغط توليد مرة أخرى"
                mPairId = ""
            Case "pending"
                Me.lblPairStatus.Caption = "في انتظار مسح كود الربط... (" & remSec & " ثانية)"
        End Select
    End If
End Sub

Attribute VB_Name = "modQRLogin"
Option Compare Database
Option Explicit

'====================================================================
' MS Access QR Unlock - VBA Helper Module
' Compatible with MS Access 2007 / 2010 / 2013 / 2016 / 2019 / 2021 / 365
' Supports both 32-bit and 64-bit Office (no external References needed)
'====================================================================

Public Const BRIDGE_BASE_URL As String = "http://127.0.0.1:8765"
Public Const MAIN_FORM_NAME As String = "frmMain"       ' <-- غيّر الاسم لاسم الفورم الرئيسي في برنامجك

' بيانات المستخدم الحالي بعد تسجيل الدخول
Public gCurrentUser As String
Public gCurrentRole As String
Public gLoginMethod As String

'--------------------------------------------------------------------
' تحديد مسار ملف local_secret.txt تلقائياً
' يفترض أن مجلد pc-bridge إما بجانب ملف Access أو في المجلد الأعلى منه
'--------------------------------------------------------------------
Public Function GetLocalToken() As String
    Dim fso As Object
    Dim candidates(1 To 3) As String
    Dim i As Long
    Dim ts As Object
    Dim p As String

    Set fso = CreateObject("Scripting.FileSystemObject")
    candidates(1) = CurrentProject.Path & "\pc-bridge\data\local_secret.txt"
    candidates(2) = CurrentProject.Path & "\..\pc-bridge\data\local_secret.txt"
    candidates(3) = "C:\access-qr-unlock\pc-bridge\data\local_secret.txt"

    For i = 1 To 3
        p = candidates(i)
        If fso.FileExists(p) Then
            Set ts = fso.OpenTextFile(p, 1, False)
            GetLocalToken = Trim$(Replace(Replace(ts.ReadAll, vbCr, ""), vbLf, ""))
            ts.Close
            Exit Function
        End If
    Next i

    GetLocalToken = ""
End Function

'--------------------------------------------------------------------
' إرسال طلب HTTP محلي لخادم الربط (127.0.0.1)
'--------------------------------------------------------------------
Private Function LocalHttpRequest(ByVal method As String, ByVal path As String, _
                                  Optional ByVal jsonBody As String = "", _
                                  Optional ByRef statusCode As Long = 0) As String
    On Error GoTo ErrHandler
    Dim http As Object
    Dim token As String

    token = GetLocalToken()
    If token = "" Then
        statusCode = -1
        LocalHttpRequest = "{""ok"":false,""error"":""local_secret_not_found""}"
        Exit Function
    End If

    Set http = CreateObject("WinHttp.WinHttpRequest.5.1")
    ' Timeouts: Resolve, Connect, Send, Receive (milliseconds)
    http.SetTimeouts 2000, 2000, 2000, 3000
    http.Open method, BRIDGE_BASE_URL & path, False
    http.SetRequestHeader "X-Local-Token", token
    http.SetRequestHeader "Content-Type", "application/json; charset=utf-8"

    If method = "POST" Then
        http.Send jsonBody
    Else
        http.Send
    End If

    statusCode = http.Status
    LocalHttpRequest = http.ResponseText
    Exit Function

ErrHandler:
    statusCode = 0
    LocalHttpRequest = "{""ok"":false,""error"":""bridge_unreachable""}"
End Function

'--------------------------------------------------------------------
' قراءة نص من استجابة JSON بسيطة بدون مكتبات خارجية
'--------------------------------------------------------------------
Public Function JsonGetString(ByVal json As String, ByVal key As String) As String
    Dim pattern As String
    Dim pos As Long, endPos As Long
    Dim ch As String, nextCh As String
    Dim result As String
    Dim i As Long

    pattern = """" & key & """:"
    pos = InStr(1, json, pattern, vbBinaryCompare)
    If pos = 0 Then
        pattern = """" & key & """: "
        pos = InStr(1, json, pattern, vbBinaryCompare)
        If pos = 0 Then Exit Function
    End If

    pos = pos + Len(pattern)
    Do While pos <= Len(json) And Mid$(json, pos, 1) = " "
        pos = pos + 1
    Loop

    If pos > Len(json) Then Exit Function
    If Mid$(json, pos, 4) = "null" Then Exit Function

    If Mid$(json, pos, 1) = """" Then
        pos = pos + 1
        i = pos
        Do While i <= Len(json)
            ch = Mid$(json, i, 1)
            If ch = "\" And i < Len(json) Then
                nextCh = Mid$(json, i + 1, 1)
                Select Case nextCh
                    Case """", "\", "/": result = result & nextCh
                    Case "n": result = result & vbLf
                    Case "r": result = result & vbCr
                    Case "t": result = result & vbTab
                    Case Else: result = result & nextCh
                End Select
                i = i + 2
            ElseIf ch = """" Then
                Exit Do
            Else
                result = result & ch
                i = i + 1
            End If
        Loop
        JsonGetString = result
    Else
        endPos = pos
        Do While endPos <= Len(json)
            ch = Mid$(json, endPos, 1)
            If ch = "," Or ch = "}" Or ch = "]" Or ch = vbCr Or ch = vbLf Then Exit Do
            endPos = endPos + 1
        Loop
        JsonGetString = Trim$(Mid$(json, pos, endPos - pos))
    End If
End Function

Public Function JsonGetLong(ByVal json As String, ByVal key As String) As Long
    Dim s As String
    s = JsonGetString(json, key)
    If IsNumeric(s) Then
        JsonGetLong = CLng(s)
    Else
        JsonGetLong = 0
    End If
End Function

'--------------------------------------------------------------------
' توليد QR عشوائي جديد لتسجيل الدخول
'--------------------------------------------------------------------
Public Function StartNewLoginQR(ByRef outSid As String, _
                                ByRef outBmpPath As String, _
                                ByRef outTtlSec As Long, _
                                Optional ByVal ttlSec As Long = 60) As Boolean
    Dim resp As String
    Dim code As Long
    Dim body As String

    body = "{""ttl"":" & CStr(ttlSec) & "}"
    resp = LocalHttpRequest("POST", "/internal/session/new", body, code)

    If code = 200 And JsonGetString(resp, "ok") = "true" Then
        outSid = JsonGetString(resp, "sid")
        outBmpPath = JsonGetString(resp, "qr_bmp_path")
        outTtlSec = JsonGetLong(resp, "ttl")
        StartNewLoginQR = (outSid <> "" And outBmpPath <> "")
    Else
        outSid = ""
        outBmpPath = ""
        outTtlSec = 0
        StartNewLoginQR = False
    End If
End Function

'--------------------------------------------------------------------
' فحص حالة QR تسجيل الدخول (pending / approved / expired / not_found)
'--------------------------------------------------------------------
Public Function CheckLoginQRStatus(ByVal sid As String, _
                                   ByRef outStatus As String, _
                                   ByRef outUsername As String, _
                                   ByRef outDeviceName As String, _
                                   ByRef outRemainingSec As Long) As Boolean
    Dim resp As String
    Dim code As Long

    resp = LocalHttpRequest("GET", "/internal/session/status?sid=" & sid & "&consume=1", "", code)
    If code = 200 Then
        outStatus = JsonGetString(resp, "status")
        outUsername = JsonGetString(resp, "username")
        outDeviceName = JsonGetString(resp, "device_name")
        outRemainingSec = JsonGetLong(resp, "remaining_sec")
        CheckLoginQRStatus = True
    Else
        outStatus = "error"
        CheckLoginQRStatus = False
    End If
End Function

'--------------------------------------------------------------------
' توليد QR لربط موبايل أندرويد جديد (من داخل شاشة المدير)
'--------------------------------------------------------------------
Public Function StartNewPairQR(ByVal username As String, _
                               ByVal label As String, _
                               ByRef outPairId As String, _
                               ByRef outBmpPath As String, _
                               ByRef outTtlSec As Long) As Boolean
    Dim resp As String
    Dim code As Long
    Dim body As String

    username = Replace(username, """", "")
    label = Replace(label, """", "")
    body = "{""username"":""" & username & """,""label"":""" & label & """,""ttl"":180}"
    resp = LocalHttpRequest("POST", "/internal/pair/new", body, code)

    If code = 200 And JsonGetString(resp, "ok") = "true" Then
        outPairId = JsonGetString(resp, "pair_id")
        outBmpPath = JsonGetString(resp, "qr_bmp_path")
        outTtlSec = JsonGetLong(resp, "ttl")
        StartNewPairQR = True
    Else
        StartNewPairQR = False
    End If
End Function

Public Function CheckPairQRStatus(ByVal pairId As String, _
                                  ByRef outStatus As String, _
                                  ByRef outDeviceName As String, _
                                  ByRef outRemainingSec As Long) As Boolean
    Dim resp As String
    Dim code As Long

    resp = LocalHttpRequest("GET", "/internal/pair/status?pair_id=" & pairId, "", code)
    If code = 200 Then
        outStatus = JsonGetString(resp, "status")
        outDeviceName = JsonGetString(resp, "paired_device_name")
        outRemainingSec = JsonGetLong(resp, "remaining_sec")
        CheckPairQRStatus = True
    Else
        outStatus = "error"
        CheckPairQRStatus = False
    End If
End Function

'--------------------------------------------------------------------
' إتمام فتح البرنامج وتسجيل حدث الدخول في tblLoginLog (إن وجد)
'--------------------------------------------------------------------
Public Sub CompleteAccessLogin(ByVal username As String, _
                               ByVal loginMethod As String, _
                               Optional ByVal deviceName As String = "")
    On Error Resume Next
    Dim roleVal As Variant
    Dim db As DAO.Database
    Dim sql As String

    gCurrentUser = username
    gLoginMethod = loginMethod

    roleVal = DLookup("UserRole", "tblUsers", "Username='" & Replace(username, "'", "''") & "'")
    If IsNull(roleVal) Then
        gCurrentRole = "User"
    Else
        gCurrentRole = CStr(roleVal)
    End If

    ' تسجيل الدخول في جدول السجل (لو الجدول موجود)
    Set db = CurrentDb
    sql = "INSERT INTO tblLoginLog (Username, LoginMethod, DeviceName, LoginTime) VALUES (" & _
          "'" & Replace(username, "'", "''") & "', " & _
          "'" & Replace(loginMethod, "'", "''") & "', " & _
          "'" & Replace(deviceName, "'", "''") & "', Now())"
    db.Execute sql, dbFailOnError

    ' فتح الفورم الرئيسي وإغلاق شاشة الدخول
    DoCmd.OpenForm MAIN_FORM_NAME
    DoCmd.Close acForm, "frmLogin", acSaveNo
End Sub

'--------------------------------------------------------------------
' فتح لوحة التحكم المحلية في المتصفح
'--------------------------------------------------------------------
Public Sub OpenBridgeAdminPage()
    Application.FollowHyperlink BRIDGE_BASE_URL & "/admin"
End Sub

'--------------------------------------------------------------------
' التحقق البديل باليوزر نيم والباسورد (احتياطي لو بطارية الموبايل خلصت)
'--------------------------------------------------------------------
Public Function VerifyPasswordFallback(ByVal username As String, ByVal password As String) As Boolean
    On Error GoTo ErrHandler
    Dim stored As Variant
    stored = DLookup("PasswordText", "tblUsers", _
                     "Username='" & Replace(username, "'", "''") & "' AND IsActive=True")
    If IsNull(stored) Then
        VerifyPasswordFallback = False
    Else
        ' مقارنة بسيطة (يُنصح بتشفير الباسورد بـ SHA-256 في بيئة الإنتاج)
        VerifyPasswordFallback = (StrComp(CStr(stored), password, vbBinaryCompare) = 0)
    End If
    Exit Function
ErrHandler:
    VerifyPasswordFallback = False
End Function

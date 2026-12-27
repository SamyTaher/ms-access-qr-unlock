-- نفّذ كل استعلام على حدة داخل MS Access (Create -> Query Design -> SQL View)

-- 1) جدول المستخدمين (لدعم الصلاحيات والدخول الاحتياطي بالباسورد)
CREATE TABLE tblUsers (
    UserID AUTOINCREMENT PRIMARY KEY,
    Username TEXT(50) NOT NULL,
    PasswordText TEXT(128),
    UserRole TEXT(30),
    IsActive YESNO
);

-- 2) جدول سجل عمليات الدخول (QR / Password)
CREATE TABLE tblLoginLog (
    LogID AUTOINCREMENT PRIMARY KEY,
    Username TEXT(50),
    LoginMethod TEXT(20),
    DeviceName TEXT(100),
    LoginTime DATETIME
);

-- 3) مستخدم مدير تجريبي (غيّر الباسورد بعد التجربة!)
INSERT INTO tblUsers (Username, PasswordText, UserRole, IsActive)
VALUES ('admin', '1234', 'Admin', True);

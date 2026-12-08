import QtQuick 2.15
import QtQuick.Controls 2.15
import SddmComponents 2.0

Rectangle {
    id: root
    width: 1080; height: 2400
    color: "#1e1e2e"

    function doLogin() {
        var u = (userBox.currentText && userBox.currentText.length > 0) ? userBox.currentText : "lindroid";
        sddm.login(u, passwordField.text, sessionBox.currentIndex);
    }

    Column {
        anchors.horizontalCenter: parent.horizontalCenter
        anchors.top: parent.top
        anchors.topMargin: parent.height * 0.14
        spacing: 24
        width: Math.min(parent.width * 0.82, 680)

        Text {
            text: "Lindroid Plasma"
            color: "white"
            font.pixelSize: 42
            anchors.horizontalCenter: parent.horizontalCenter
        }
        ComboBox {
            id: userBox
            width: parent.width; height: 72
            font.pixelSize: 28
            model: userModel
            Component.onCompleted: userBox.currentIndex = Math.max(0, userModel.lastIndex)
        }
        ComboBox {
            id: sessionBox
            width: parent.width; height: 72
            font.pixelSize: 24
            model: sessionModel
            Component.onCompleted: sessionBox.currentIndex = Math.max(0, sessionModel.lastIndex)
        }
        TextField {
            id: passwordField
            width: parent.width; height: 80
            font.pixelSize: 32
            echoMode: TextInput.Password
            placeholderText: "Password"
            focus: true
            onAccepted: root.doLogin()
        }
        Button {
            text: "Log In"
            width: parent.width; height: 80
            font.pixelSize: 30
            onClicked: root.doLogin()
        }
    }
}

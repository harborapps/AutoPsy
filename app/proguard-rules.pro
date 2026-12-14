# Reflection used for the RFCOMM channel-1 fallback on clone adapters.
-keepclassmembers class android.bluetooth.BluetoothDevice { *** createRfcommSocket(int); }

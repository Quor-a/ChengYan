/*
 * This file is auto-generated.  DO NOT MODIFY.
 */
package com.seltran;
/**
 * Seltran Shizuku UserService AIDL（特权进程内执行，对齐 开源上游 的 ISeltranShellService 机制）。
 * 
 * 经 Shizuku.bindUserService 绑到 shell uid 特权进程：
 *  - exec/execTimed：特权 shell 命令（免 newProcess 私有 API）
 *  - 虚拟屏通道：shell 进程里 createVirtualDisplay，画面经 App 传入的 Surface
 *    回到本进程 ImageReader —— 截图不依赖无障碍、不依赖 screencap。
 * 
 * ⚠️ AIDL 一改必须把 ShizukuUserService.VERSION +1（否则特权进程还是旧接口）。
 */
public interface ISeltranShellService extends android.os.IInterface
{
  /** Default implementation for ISeltranShellService. */
  public static class Default implements com.seltran.ISeltranShellService
  {
    @Override public void destroy() throws android.os.RemoteException
    {
    }
    @Override public java.lang.String exec(java.lang.String command) throws android.os.RemoteException
    {
      return null;
    }
    @Override public java.lang.String execTimed(java.lang.String command, long timeoutMs) throws android.os.RemoteException
    {
      return null;
    }
    @Override public int createDisplay(android.view.Surface surface, int width, int height, int dpi) throws android.os.RemoteException
    {
      return 0;
    }
    @Override public void releaseDisplay(int displayId) throws android.os.RemoteException
    {
    }
    @Override public int startApp(int displayId, java.lang.String packageName) throws android.os.RemoteException
    {
      return 0;
    }
    @Override public boolean injectTap(int displayId, int x, int y) throws android.os.RemoteException
    {
      return false;
    }
    @Override public boolean injectKey(int displayId, int keyCode) throws android.os.RemoteException
    {
      return false;
    }
    @Override public boolean injectStroke(int displayId, int[] xs, int[] ys, long[] times) throws android.os.RemoteException
    {
      return false;
    }
    @Override public int topTaskId(int displayId) throws android.os.RemoteException
    {
      return 0;
    }
    @Override public java.lang.String topActivity(int displayId) throws android.os.RemoteException
    {
      return null;
    }
    @Override public boolean pokeUserActivity(int displayId) throws android.os.RemoteException
    {
      return false;
    }
    @Override public int restartApp(int displayId, java.lang.String packageName) throws android.os.RemoteException
    {
      return 0;
    }
    @Override public boolean moveTaskTo(int taskId, int displayId) throws android.os.RemoteException
    {
      return false;
    }
    @Override public int displayOfTask(int taskId) throws android.os.RemoteException
    {
      return 0;
    }
    @Override public java.lang.String packageOfTask(int taskId) throws android.os.RemoteException
    {
      return null;
    }
    @Override public int userOfTask(int taskId) throws android.os.RemoteException
    {
      return 0;
    }
    @Override public int displayOfPackage(java.lang.String packageName) throws android.os.RemoteException
    {
      return 0;
    }
    @Override public android.os.Bundle appCopyUsers() throws android.os.RemoteException
    {
      return null;
    }
    @Override public int startAppInUser(int displayId, java.lang.String packageName, int userId, boolean cold) throws android.os.RemoteException
    {
      return 0;
    }
    @Override public java.lang.String listPackages(int userId) throws android.os.RemoteException
    {
      return null;
    }
    @Override public int watchMainScreen(int windowMs) throws android.os.RemoteException
    {
      return 0;
    }
    @Override public android.os.Bundle mainArrivals(long sinceUptimeMs) throws android.os.RemoteException
    {
      return null;
    }
    @Override public boolean wakeDevice() throws android.os.RemoteException
    {
      return false;
    }
    @Override
    public android.os.IBinder asBinder() {
      return null;
    }
  }
  /** Local-side IPC implementation stub class. */
  public static abstract class Stub extends android.os.Binder implements com.seltran.ISeltranShellService
  {
    /** Construct the stub at attach it to the interface. */
    public Stub()
    {
      this.attachInterface(this, DESCRIPTOR);
    }
    /**
     * Cast an IBinder object into an com.seltran.ISeltranShellService interface,
     * generating a proxy if needed.
     */
    public static com.seltran.ISeltranShellService asInterface(android.os.IBinder obj)
    {
      if ((obj==null)) {
        return null;
      }
      android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
      if (((iin!=null)&&(iin instanceof com.seltran.ISeltranShellService))) {
        return ((com.seltran.ISeltranShellService)iin);
      }
      return new com.seltran.ISeltranShellService.Stub.Proxy(obj);
    }
    @Override public android.os.IBinder asBinder()
    {
      return this;
    }
    @Override public boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags) throws android.os.RemoteException
    {
      java.lang.String descriptor = DESCRIPTOR;
      if (code >= android.os.IBinder.FIRST_CALL_TRANSACTION && code <= android.os.IBinder.LAST_CALL_TRANSACTION) {
        data.enforceInterface(descriptor);
      }
      switch (code)
      {
        case INTERFACE_TRANSACTION:
        {
          reply.writeString(descriptor);
          return true;
        }
      }
      switch (code)
      {
        case TRANSACTION_destroy:
        {
          this.destroy();
          reply.writeNoException();
          break;
        }
        case TRANSACTION_exec:
        {
          java.lang.String _arg0;
          _arg0 = data.readString();
          java.lang.String _result = this.exec(_arg0);
          reply.writeNoException();
          reply.writeString(_result);
          break;
        }
        case TRANSACTION_execTimed:
        {
          java.lang.String _arg0;
          _arg0 = data.readString();
          long _arg1;
          _arg1 = data.readLong();
          java.lang.String _result = this.execTimed(_arg0, _arg1);
          reply.writeNoException();
          reply.writeString(_result);
          break;
        }
        case TRANSACTION_createDisplay:
        {
          android.view.Surface _arg0;
          _arg0 = _Parcel.readTypedObject(data, android.view.Surface.CREATOR);
          int _arg1;
          _arg1 = data.readInt();
          int _arg2;
          _arg2 = data.readInt();
          int _arg3;
          _arg3 = data.readInt();
          int _result = this.createDisplay(_arg0, _arg1, _arg2, _arg3);
          reply.writeNoException();
          reply.writeInt(_result);
          break;
        }
        case TRANSACTION_releaseDisplay:
        {
          int _arg0;
          _arg0 = data.readInt();
          this.releaseDisplay(_arg0);
          reply.writeNoException();
          break;
        }
        case TRANSACTION_startApp:
        {
          int _arg0;
          _arg0 = data.readInt();
          java.lang.String _arg1;
          _arg1 = data.readString();
          int _result = this.startApp(_arg0, _arg1);
          reply.writeNoException();
          reply.writeInt(_result);
          break;
        }
        case TRANSACTION_injectTap:
        {
          int _arg0;
          _arg0 = data.readInt();
          int _arg1;
          _arg1 = data.readInt();
          int _arg2;
          _arg2 = data.readInt();
          boolean _result = this.injectTap(_arg0, _arg1, _arg2);
          reply.writeNoException();
          reply.writeInt(((_result)?(1):(0)));
          break;
        }
        case TRANSACTION_injectKey:
        {
          int _arg0;
          _arg0 = data.readInt();
          int _arg1;
          _arg1 = data.readInt();
          boolean _result = this.injectKey(_arg0, _arg1);
          reply.writeNoException();
          reply.writeInt(((_result)?(1):(0)));
          break;
        }
        case TRANSACTION_injectStroke:
        {
          int _arg0;
          _arg0 = data.readInt();
          int[] _arg1;
          _arg1 = data.createIntArray();
          int[] _arg2;
          _arg2 = data.createIntArray();
          long[] _arg3;
          _arg3 = data.createLongArray();
          boolean _result = this.injectStroke(_arg0, _arg1, _arg2, _arg3);
          reply.writeNoException();
          reply.writeInt(((_result)?(1):(0)));
          break;
        }
        case TRANSACTION_topTaskId:
        {
          int _arg0;
          _arg0 = data.readInt();
          int _result = this.topTaskId(_arg0);
          reply.writeNoException();
          reply.writeInt(_result);
          break;
        }
        case TRANSACTION_topActivity:
        {
          int _arg0;
          _arg0 = data.readInt();
          java.lang.String _result = this.topActivity(_arg0);
          reply.writeNoException();
          reply.writeString(_result);
          break;
        }
        case TRANSACTION_pokeUserActivity:
        {
          int _arg0;
          _arg0 = data.readInt();
          boolean _result = this.pokeUserActivity(_arg0);
          reply.writeNoException();
          reply.writeInt(((_result)?(1):(0)));
          break;
        }
        case TRANSACTION_restartApp:
        {
          int _arg0;
          _arg0 = data.readInt();
          java.lang.String _arg1;
          _arg1 = data.readString();
          int _result = this.restartApp(_arg0, _arg1);
          reply.writeNoException();
          reply.writeInt(_result);
          break;
        }
        case TRANSACTION_moveTaskTo:
        {
          int _arg0;
          _arg0 = data.readInt();
          int _arg1;
          _arg1 = data.readInt();
          boolean _result = this.moveTaskTo(_arg0, _arg1);
          reply.writeNoException();
          reply.writeInt(((_result)?(1):(0)));
          break;
        }
        case TRANSACTION_displayOfTask:
        {
          int _arg0;
          _arg0 = data.readInt();
          int _result = this.displayOfTask(_arg0);
          reply.writeNoException();
          reply.writeInt(_result);
          break;
        }
        case TRANSACTION_packageOfTask:
        {
          int _arg0;
          _arg0 = data.readInt();
          java.lang.String _result = this.packageOfTask(_arg0);
          reply.writeNoException();
          reply.writeString(_result);
          break;
        }
        case TRANSACTION_userOfTask:
        {
          int _arg0;
          _arg0 = data.readInt();
          int _result = this.userOfTask(_arg0);
          reply.writeNoException();
          reply.writeInt(_result);
          break;
        }
        case TRANSACTION_displayOfPackage:
        {
          java.lang.String _arg0;
          _arg0 = data.readString();
          int _result = this.displayOfPackage(_arg0);
          reply.writeNoException();
          reply.writeInt(_result);
          break;
        }
        case TRANSACTION_appCopyUsers:
        {
          android.os.Bundle _result = this.appCopyUsers();
          reply.writeNoException();
          if ((_result!=null)) {
            reply.writeInt(1);
            _result.writeToParcel(reply, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          }
          else {
            reply.writeInt(0);
          }
          break;
        }
        case TRANSACTION_startAppInUser:
        {
          int _arg0;
          _arg0 = data.readInt();
          java.lang.String _arg1;
          _arg1 = data.readString();
          int _arg2;
          _arg2 = data.readInt();
          boolean _arg3;
          _arg3 = (0!=data.readInt());
          int _result = this.startAppInUser(_arg0, _arg1, _arg2, _arg3);
          reply.writeNoException();
          reply.writeInt(_result);
          break;
        }
        case TRANSACTION_listPackages:
        {
          int _arg0;
          _arg0 = data.readInt();
          java.lang.String _result = this.listPackages(_arg0);
          reply.writeNoException();
          reply.writeString(_result);
          break;
        }
        case TRANSACTION_watchMainScreen:
        {
          int _arg0;
          _arg0 = data.readInt();
          int _result = this.watchMainScreen(_arg0);
          reply.writeNoException();
          reply.writeInt(_result);
          break;
        }
        case TRANSACTION_mainArrivals:
        {
          long _arg0;
          _arg0 = data.readLong();
          android.os.Bundle _result = this.mainArrivals(_arg0);
          reply.writeNoException();
          if ((_result!=null)) {
            reply.writeInt(1);
            _result.writeToParcel(reply, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          }
          else {
            reply.writeInt(0);
          }
          break;
        }
        case TRANSACTION_wakeDevice:
        {
          boolean _result = this.wakeDevice();
          reply.writeNoException();
          reply.writeInt(((_result)?(1):(0)));
          break;
        }
        default:
        {
          return super.onTransact(code, data, reply, flags);
        }
      }
      return true;
    }
    private static class Proxy implements com.seltran.ISeltranShellService
    {
      private android.os.IBinder mRemote;
      Proxy(android.os.IBinder remote)
      {
        mRemote = remote;
      }
      @Override public android.os.IBinder asBinder()
      {
        return mRemote;
      }
      public java.lang.String getInterfaceDescriptor()
      {
        return DESCRIPTOR;
      }
      @Override public void destroy() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_destroy, _data, _reply, 0);
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override public java.lang.String exec(java.lang.String command) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        java.lang.String _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeString(command);
          boolean _status = mRemote.transact(Stub.TRANSACTION_exec, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readString();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public java.lang.String execTimed(java.lang.String command, long timeoutMs) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        java.lang.String _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeString(command);
          _data.writeLong(timeoutMs);
          boolean _status = mRemote.transact(Stub.TRANSACTION_execTimed, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readString();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public int createDisplay(android.view.Surface surface, int width, int height, int dpi) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        int _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _Parcel.writeTypedObject(_data, surface, 0);
          _data.writeInt(width);
          _data.writeInt(height);
          _data.writeInt(dpi);
          boolean _status = mRemote.transact(Stub.TRANSACTION_createDisplay, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readInt();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public void releaseDisplay(int displayId) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(displayId);
          boolean _status = mRemote.transact(Stub.TRANSACTION_releaseDisplay, _data, _reply, 0);
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override public int startApp(int displayId, java.lang.String packageName) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        int _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(displayId);
          _data.writeString(packageName);
          boolean _status = mRemote.transact(Stub.TRANSACTION_startApp, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readInt();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public boolean injectTap(int displayId, int x, int y) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        boolean _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(displayId);
          _data.writeInt(x);
          _data.writeInt(y);
          boolean _status = mRemote.transact(Stub.TRANSACTION_injectTap, _data, _reply, 0);
          _reply.readException();
          _result = (0!=_reply.readInt());
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public boolean injectKey(int displayId, int keyCode) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        boolean _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(displayId);
          _data.writeInt(keyCode);
          boolean _status = mRemote.transact(Stub.TRANSACTION_injectKey, _data, _reply, 0);
          _reply.readException();
          _result = (0!=_reply.readInt());
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public boolean injectStroke(int displayId, int[] xs, int[] ys, long[] times) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        boolean _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(displayId);
          _data.writeIntArray(xs);
          _data.writeIntArray(ys);
          _data.writeLongArray(times);
          boolean _status = mRemote.transact(Stub.TRANSACTION_injectStroke, _data, _reply, 0);
          _reply.readException();
          _result = (0!=_reply.readInt());
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public int topTaskId(int displayId) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        int _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(displayId);
          boolean _status = mRemote.transact(Stub.TRANSACTION_topTaskId, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readInt();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public java.lang.String topActivity(int displayId) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        java.lang.String _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(displayId);
          boolean _status = mRemote.transact(Stub.TRANSACTION_topActivity, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readString();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public boolean pokeUserActivity(int displayId) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        boolean _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(displayId);
          boolean _status = mRemote.transact(Stub.TRANSACTION_pokeUserActivity, _data, _reply, 0);
          _reply.readException();
          _result = (0!=_reply.readInt());
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public int restartApp(int displayId, java.lang.String packageName) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        int _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(displayId);
          _data.writeString(packageName);
          boolean _status = mRemote.transact(Stub.TRANSACTION_restartApp, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readInt();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public boolean moveTaskTo(int taskId, int displayId) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        boolean _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(taskId);
          _data.writeInt(displayId);
          boolean _status = mRemote.transact(Stub.TRANSACTION_moveTaskTo, _data, _reply, 0);
          _reply.readException();
          _result = (0!=_reply.readInt());
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public int displayOfTask(int taskId) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        int _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(taskId);
          boolean _status = mRemote.transact(Stub.TRANSACTION_displayOfTask, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readInt();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public java.lang.String packageOfTask(int taskId) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        java.lang.String _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(taskId);
          boolean _status = mRemote.transact(Stub.TRANSACTION_packageOfTask, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readString();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public int userOfTask(int taskId) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        int _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(taskId);
          boolean _status = mRemote.transact(Stub.TRANSACTION_userOfTask, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readInt();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public int displayOfPackage(java.lang.String packageName) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        int _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeString(packageName);
          boolean _status = mRemote.transact(Stub.TRANSACTION_displayOfPackage, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readInt();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public android.os.Bundle appCopyUsers() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.os.Bundle _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_appCopyUsers, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readInt() != 0 ? android.os.Bundle.CREATOR.createFromParcel(_reply) : null;
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public int startAppInUser(int displayId, java.lang.String packageName, int userId, boolean cold) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        int _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(displayId);
          _data.writeString(packageName);
          _data.writeInt(userId);
          _data.writeInt(((cold)?(1):(0)));
          boolean _status = mRemote.transact(Stub.TRANSACTION_startAppInUser, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readInt();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public java.lang.String listPackages(int userId) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        java.lang.String _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(userId);
          boolean _status = mRemote.transact(Stub.TRANSACTION_listPackages, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readString();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public int watchMainScreen(int windowMs) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        int _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(windowMs);
          boolean _status = mRemote.transact(Stub.TRANSACTION_watchMainScreen, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readInt();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public android.os.Bundle mainArrivals(long sinceUptimeMs) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.os.Bundle _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeLong(sinceUptimeMs);
          boolean _status = mRemote.transact(Stub.TRANSACTION_mainArrivals, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readInt() != 0 ? android.os.Bundle.CREATOR.createFromParcel(_reply) : null;
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public boolean wakeDevice() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        boolean _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_wakeDevice, _data, _reply, 0);
          _reply.readException();
          _result = (0!=_reply.readInt());
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
    }
    static final int TRANSACTION_destroy = (android.os.IBinder.FIRST_CALL_TRANSACTION + 16777114);
    static final int TRANSACTION_exec = (android.os.IBinder.FIRST_CALL_TRANSACTION + 1);
    static final int TRANSACTION_execTimed = (android.os.IBinder.FIRST_CALL_TRANSACTION + 4);
    static final int TRANSACTION_createDisplay = (android.os.IBinder.FIRST_CALL_TRANSACTION + 6);
    static final int TRANSACTION_releaseDisplay = (android.os.IBinder.FIRST_CALL_TRANSACTION + 7);
    static final int TRANSACTION_startApp = (android.os.IBinder.FIRST_CALL_TRANSACTION + 8);
    static final int TRANSACTION_injectTap = (android.os.IBinder.FIRST_CALL_TRANSACTION + 9);
    static final int TRANSACTION_injectKey = (android.os.IBinder.FIRST_CALL_TRANSACTION + 10);
    static final int TRANSACTION_injectStroke = (android.os.IBinder.FIRST_CALL_TRANSACTION + 11);
    static final int TRANSACTION_topTaskId = (android.os.IBinder.FIRST_CALL_TRANSACTION + 12);
    static final int TRANSACTION_topActivity = (android.os.IBinder.FIRST_CALL_TRANSACTION + 13);
    static final int TRANSACTION_pokeUserActivity = (android.os.IBinder.FIRST_CALL_TRANSACTION + 47);
    static final int TRANSACTION_restartApp = (android.os.IBinder.FIRST_CALL_TRANSACTION + 60);
    static final int TRANSACTION_moveTaskTo = (android.os.IBinder.FIRST_CALL_TRANSACTION + 61);
    static final int TRANSACTION_displayOfTask = (android.os.IBinder.FIRST_CALL_TRANSACTION + 62);
    static final int TRANSACTION_packageOfTask = (android.os.IBinder.FIRST_CALL_TRANSACTION + 63);
    static final int TRANSACTION_userOfTask = (android.os.IBinder.FIRST_CALL_TRANSACTION + 64);
    static final int TRANSACTION_displayOfPackage = (android.os.IBinder.FIRST_CALL_TRANSACTION + 65);
    static final int TRANSACTION_appCopyUsers = (android.os.IBinder.FIRST_CALL_TRANSACTION + 66);
    static final int TRANSACTION_startAppInUser = (android.os.IBinder.FIRST_CALL_TRANSACTION + 67);
    static final int TRANSACTION_listPackages = (android.os.IBinder.FIRST_CALL_TRANSACTION + 68);
    static final int TRANSACTION_watchMainScreen = (android.os.IBinder.FIRST_CALL_TRANSACTION + 69);
    static final int TRANSACTION_mainArrivals = (android.os.IBinder.FIRST_CALL_TRANSACTION + 70);
    static final int TRANSACTION_wakeDevice = (android.os.IBinder.FIRST_CALL_TRANSACTION + 71);
  }
  public static final java.lang.String DESCRIPTOR = "com.seltran.ISeltranShellService";
  public void destroy() throws android.os.RemoteException;
  public java.lang.String exec(java.lang.String command) throws android.os.RemoteException;
  public java.lang.String execTimed(java.lang.String command, long timeoutMs) throws android.os.RemoteException;
  public int createDisplay(android.view.Surface surface, int width, int height, int dpi) throws android.os.RemoteException;
  public void releaseDisplay(int displayId) throws android.os.RemoteException;
  public int startApp(int displayId, java.lang.String packageName) throws android.os.RemoteException;
  public boolean injectTap(int displayId, int x, int y) throws android.os.RemoteException;
  public boolean injectKey(int displayId, int keyCode) throws android.os.RemoteException;
  public boolean injectStroke(int displayId, int[] xs, int[] ys, long[] times) throws android.os.RemoteException;
  public int topTaskId(int displayId) throws android.os.RemoteException;
  public java.lang.String topActivity(int displayId) throws android.os.RemoteException;
  public boolean pokeUserActivity(int displayId) throws android.os.RemoteException;
  public int restartApp(int displayId, java.lang.String packageName) throws android.os.RemoteException;
  public boolean moveTaskTo(int taskId, int displayId) throws android.os.RemoteException;
  public int displayOfTask(int taskId) throws android.os.RemoteException;
  public java.lang.String packageOfTask(int taskId) throws android.os.RemoteException;
  public int userOfTask(int taskId) throws android.os.RemoteException;
  public int displayOfPackage(java.lang.String packageName) throws android.os.RemoteException;
  public android.os.Bundle appCopyUsers() throws android.os.RemoteException;
  public int startAppInUser(int displayId, java.lang.String packageName, int userId, boolean cold) throws android.os.RemoteException;
  public java.lang.String listPackages(int userId) throws android.os.RemoteException;
  public int watchMainScreen(int windowMs) throws android.os.RemoteException;
  public android.os.Bundle mainArrivals(long sinceUptimeMs) throws android.os.RemoteException;
  public boolean wakeDevice() throws android.os.RemoteException;
  /** @hide */
  static class _Parcel {
    static private <T> T readTypedObject(
        android.os.Parcel parcel,
        android.os.Parcelable.Creator<T> c) {
      if (parcel.readInt() != 0) {
          return c.createFromParcel(parcel);
      } else {
          return null;
      }
    }
    static private <T extends android.os.Parcelable> void writeTypedObject(
        android.os.Parcel parcel, T value, int parcelableFlags) {
      if (value != null) {
        parcel.writeInt(1);
        value.writeToParcel(parcel, parcelableFlags);
      } else {
        parcel.writeInt(0);
      }
    }
  }
}

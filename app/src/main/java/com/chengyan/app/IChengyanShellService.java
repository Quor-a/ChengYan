/*
 * This file is auto-generated.  DO NOT MODIFY.
 */
package com.chengyan.app;
/**
 * 澄言 Shizuku UserService AIDL（特权进程内执行，对齐 zorv AI 的 IQuroShellService 机制）。
 * 
 * 经 Shizuku.bindUserService 绑到 shell uid 特权进程：
 *  - exec/execTimed：特权 shell 命令（免 newProcess 私有 API）
 *  - 虚拟屏通道：shell 进程里 createVirtualDisplay，画面经 App 传入的 Surface
 *    回到本进程 ImageReader —— 截图不依赖无障碍、不依赖 screencap。
 * 
 * ⚠️ AIDL 一改必须把 ShizukuUserService.VERSION +1（否则特权进程还是旧接口）。
 */
public interface IChengyanShellService extends android.os.IInterface
{
  /** Default implementation for IChengyanShellService. */
  public static class Default implements com.chengyan.app.IChengyanShellService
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
    @Override
    public android.os.IBinder asBinder() {
      return null;
    }
  }
  /** Local-side IPC implementation stub class. */
  public static abstract class Stub extends android.os.Binder implements com.chengyan.app.IChengyanShellService
  {
    /** Construct the stub at attach it to the interface. */
    public Stub()
    {
      this.attachInterface(this, DESCRIPTOR);
    }
    /**
     * Cast an IBinder object into an com.chengyan.app.IChengyanShellService interface,
     * generating a proxy if needed.
     */
    public static com.chengyan.app.IChengyanShellService asInterface(android.os.IBinder obj)
    {
      if ((obj==null)) {
        return null;
      }
      android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
      if (((iin!=null)&&(iin instanceof com.chengyan.app.IChengyanShellService))) {
        return ((com.chengyan.app.IChengyanShellService)iin);
      }
      return new com.chengyan.app.IChengyanShellService.Stub.Proxy(obj);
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
        default:
        {
          return super.onTransact(code, data, reply, flags);
        }
      }
      return true;
    }
    private static class Proxy implements com.chengyan.app.IChengyanShellService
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
  }
  public static final java.lang.String DESCRIPTOR = "com.chengyan.app.IChengyanShellService";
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

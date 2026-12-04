package com.osmium.sound.companion;

import android.os.Looper;

import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class SqueezerRepository {
    private final Map<Class<?>, MutableLiveData<?>> liveData = new ConcurrentHashMap<>();
    /** Wrapper → its LiveData, so observeForever subscriptions can be removed. */
    private final Map<Observer<?>, MutableLiveData<?>> foreverObservers = new ConcurrentHashMap<>();

    @SuppressWarnings("unchecked")
    private <T> MutableLiveData<T> get(Class<T> clazz) {
        MutableLiveData<T> data = (MutableLiveData<T>) liveData.get(clazz);
        if (data == null) {
            liveData.put(clazz, data = new MutableLiveData<>());
        }
        return data;
    }

    @SuppressWarnings("unchecked")
    public <T> void observe(LifecycleOwner owner, Observer<T> observer, T[] ... reified) {
        MutableLiveData<T> data = get((Class<T>) reified.getClass().getComponentType());
        data.observe(owner, t -> {
            if (t != null) {
                observer.onChanged(t);
            }
        });
    }

    @SuppressWarnings("unchecked")
    public <T> void post(T event, T[] ... reified) {
        MutableLiveData<T> data = get((Class<T>) reified.getClass().getComponentType());
        setValue(data, event);
    }

    private <T> void setValue(MutableLiveData<T> data, T value) {
        if (Looper.getMainLooper() == Looper.myLooper()) data.setValue(value); else data.postValue(value);
    }

    /**
     * observeForever wraps the caller's observer in a null-filtering lambda and
     * registers THAT with LiveData. Removal therefore has to use the wrapper, not
     * the original observer (which LiveData never saw, and which — being a method
     * reference — is a different instance at every call site anyway). So the
     * wrapper is returned and also recorded here; callers keep it and pass it to
     * {@link #removeObserver(Observer)} to actually unsubscribe.
     */
    @SuppressWarnings("unchecked")
    public <T> Observer<T> observeForever(Observer<T> observer, T[] ... reified) {
        MutableLiveData<T> data = get((Class<T>) reified.getClass().getComponentType());
        Observer<T> wrapper = t -> {
            if (t != null) {
                observer.onChanged(t);
            }
        };
        data.observeForever(wrapper);
        foreverObservers.put(wrapper, data);
        return wrapper;
    }

    /** Unsubscribes a wrapper returned by {@link #observeForever}. No-op otherwise. */
    @SuppressWarnings("unchecked")
    public <T> void removeObserver(Observer<T> wrapper) {
        MutableLiveData<T> data = (MutableLiveData<T>) foreverObservers.remove(wrapper);
        if (data != null) {
            data.removeObserver(wrapper);
        }
    }

    public void removeEvents() {
        liveData.values().forEach(data -> setValue(data, null));
    }
}

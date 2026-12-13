package com.tony.opengbox.core.engine.client

import android.app.AppComponentFactory
import android.app.Application
import android.app.Service
import android.content.ContentProvider
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build

/** Shared by Application, Service and Provider creation in one guest runtime. */
class GuestComponentFactory(loader: ClassLoader, info: ApplicationInfo?) {
    private val factory: AppComponentFactory? = if (Build.VERSION.SDK_INT >= 28) {
        val name = info?.appComponentFactory
        if (name.isNullOrBlank()) AppComponentFactory()
        else loader.loadClass(name).getDeclaredConstructor().newInstance() as AppComponentFactory
    } else null

    fun application(loader: ClassLoader, name: String): Application =
        if (Build.VERSION.SDK_INT >= 28) factory!!.instantiateApplication(loader, name)
        else loader.loadClass(name).getDeclaredConstructor().newInstance() as Application

    fun activity(loader: ClassLoader, name: String, intent: Intent): android.app.Activity =
        if (Build.VERSION.SDK_INT >= 28) factory!!.instantiateActivity(loader, name, intent)
        else loader.loadClass(name).getDeclaredConstructor().newInstance() as android.app.Activity

    fun service(loader: ClassLoader, name: String, intent: Intent): Service =
        if (Build.VERSION.SDK_INT >= 28) factory!!.instantiateService(loader, name, intent)
        else loader.loadClass(name).getDeclaredConstructor().newInstance() as Service

    fun receiver(loader: ClassLoader, name: String, intent: Intent): android.content.BroadcastReceiver =
        if (Build.VERSION.SDK_INT >= 28) factory!!.instantiateReceiver(loader, name, intent)
        else loader.loadClass(name).getDeclaredConstructor().newInstance() as android.content.BroadcastReceiver

    fun provider(loader: ClassLoader, name: String): ContentProvider =
        if (Build.VERSION.SDK_INT >= 28) factory!!.instantiateProvider(loader, name)
        else loader.loadClass(name).getDeclaredConstructor().newInstance() as ContentProvider
}

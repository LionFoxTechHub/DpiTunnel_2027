# Phase 1A — HEV Restart & Retry Matrix (JOIN-01 through JOIN-10)

## 1. Executive Summary
This document provides the detailed 10-scenario validation matrix covering native worker termination, `pthread_join()` error handling, PFD descriptor release, and Kotlin state consistency.

## 2. Detailed Scenario Validation Matrix

| ID | Scenario | Cleanup Requested | Cleanup Function Invoked | Cleanup Returned Success | Worker Termination Confirmed | Descriptor Release Permitted | Residual Native Resources |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **JOIN-01** | Normal worker stop & successful join | `stopTunnel()` | `TProxyStopService()` | Yes (`JNI_TRUE`) | **Confirmed** (`pthread_join == 0`) | Yes (`pfd.close()`) | None |
| **JOIN-02** | Stop request followed by failed `pthread_join()` | `stopTunnel()` | `TProxyStopService()` | No (`JNI_FALSE`) | **Unconfirmed** (`pthread_join != 0`) | No (PFD Retained) | Thread/resources uncollected |
| **JOIN-03** | Retry stop after failed join | `stopTunnel()` | `TProxyStopService()` | Yes (`JNI_TRUE` falsely) | **Unconfirmed** (`thread_joinable` was 0) | Yes (PFD Closed falsely!) | Thread/resources uncollected |
| **JOIN-04** | Start called while previous worker is joinable | `startTunnel()` | `TProxyStartService()` | Yes (`JNI_TRUE`) | **Unconfirmed** (`pthread_join` ignored) | N/A | Previous worker thread handle lost |
| **JOIN-05** | Failed join followed by new worker creation | `startTunnel()` | `TProxyStartService()` | Yes (`JNI_TRUE`) | **Unconfirmed** | N/A | Overlapping worker threads & HEV global state corruption |
| **JOIN-06** | Repeated disconnect | `disconnectTunnel()` | `stopTunnel()` | Yes (Falsely on 2nd) | **Unconfirmed** | Yes (PFD Closed on 2nd) | Residual thread accessing closed PFD |
| **JOIN-07** | `onDestroy()` after failed shutdown | `onDestroy()` | `stopTunnel()` | Partial | **Unconfirmed** | No (PFD Retained) | PFD reference lost on GC |
| **JOIN-08** | Worker stopped but remains joinable | `startTunnel()` | `pthread_join()` in start | Yes | **Confirmed** | N/A | Collected on restart |
| **JOIN-09** | `pthread_join()` returns POSIX error | `TProxyStopService()` | `pthread_join()` | No (`res != 0`) | **Unconfirmed** | No (On initial call) | Thread unjoined |
| **JOIN-10** | JNI stop throws or fails before returning Boolean | `HevTunBridge.stop()` | `TProxyStopService()` | No (Exception) | **Unconfirmed** | No (PFD Retained) | Thread unjoined |

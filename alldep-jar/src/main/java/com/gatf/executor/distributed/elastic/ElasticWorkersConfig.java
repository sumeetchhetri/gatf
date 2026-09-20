/*
    Copyright 2013-2026, Sumeet Chhetri

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
*/
package com.gatf.executor.distributed.elastic;

import java.io.Serializable;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlRootElement;

/**
 * Δ196: the {@code workers} block. When set on a distributed load run, the coordinator starts {@code count} GATF
 * listener workers as Docker containers or as one Kubernetes Job for the run, waits until they are ready, distributes
 * to them like to {@code distributedNodes}, and always removes them at the end. There is deliberately <b>no secret
 * field</b>: the shared secret is the coordinator's {@code gatf.dist.secret} (or a fresh one per run) and reaches the
 * workers only as a mounted file; a TLS keystore password is read from the environment variable named here.
 */
@JacksonXmlRootElement(localName = "workers")
@JsonAutoDetect(getterVisibility = Visibility.NONE, fieldVisibility = Visibility.ANY, isGetterVisibility = Visibility.NONE)
@JsonInclude(value = Include.NON_NULL)
public class ElasticWorkersConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    /** {@code docker} or {@code kubernetes} (alias {@code k8s}). Required. */
    private String mode;
    /** Number of workers to start (1..256). Required. */
    private Integer count;
    /** Worker image. Docker default: {@code eclipse-temurin:21-jre} with the coordinator's own jar mounted. Required for Kubernetes: an image that holds the GATF jar at {@code imageJarPath}. */
    private String image;
    /** Docker only: host path of the GATF jar to mount read-only into each worker. Default: the jar the coordinator runs from, when {@code image} is not set. */
    private String jar;
    /** Path of the GATF jar inside the worker (default {@code /opt/gatf/gatf.jar}). */
    private String imageJarPath;
    /** Listener port inside each worker (default 9567). */
    private Integer port;
    /** Docker only: a network to attach the workers to; the coordinator then reaches them by container name (run the coordinator on the same network). Unset: each worker's port is published on {@code publishHost}. */
    private String network;
    /** Docker only: host address the worker ports are published on when no {@code network} is set (default {@code 127.0.0.1}). */
    private String publishHost;
    /** Kubernetes only: namespace for the Job and its Secret (default {@code default}). */
    private String namespace;
    /** Kubernetes only: kubectl context to use. Default: the current context. */
    private String kubeContext;
    /** CPU limit per worker, e.g. {@code 2} or {@code 500m} (Kubernetes form; Docker gets the same value in cores). */
    private String cpu;
    /** Memory limit per worker, e.g. {@code 2Gi} or {@code 512Mi} (Ki, Mi, Gi, k, M or G). */
    private String memory;
    /** Seconds to wait for every worker to be ready (default 120, clamped to 5..1800). Fewer ready workers fail the run, after teardown. */
    private Integer readyTimeoutSeconds;
    /** Kubernetes only: the Job's {@code activeDeadlineSeconds}, a backstop if the coordinator dies before teardown (default 21600). */
    private Integer maxLifetimeSeconds;
    /** Path, on the coordinator, of the keystore the workers serve TLS with. Required when the coordinator runs with {@code -Dgatf.dist.tls=true}. */
    private String tlsKeyStore;
    /** Keystore type of {@code tlsKeyStore} (default {@code PKCS12}). */
    private String tlsKeyStoreType;
    /** Name of the coordinator's environment variable holding the keystore password. The password reaches the workers only as a mounted file. */
    private String tlsKeyStorePasswordEnv;
    /** The Docker CLI to run: {@code docker}, {@code podman} or {@code nerdctl}, or a path to one (default {@code docker}). */
    private String dockerBinary;
    /** The kubectl CLI to run: {@code kubectl} or {@code oc}, or a path to one (default {@code kubectl}). */
    private String kubectlBinary;

    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = mode; }
    public Integer getCount() { return count; }
    public void setCount(Integer count) { this.count = count; }
    public String getImage() { return image; }
    public void setImage(String image) { this.image = image; }
    public String getJar() { return jar; }
    public void setJar(String jar) { this.jar = jar; }
    public String getImageJarPath() { return imageJarPath; }
    public void setImageJarPath(String imageJarPath) { this.imageJarPath = imageJarPath; }
    public Integer getPort() { return port; }
    public void setPort(Integer port) { this.port = port; }
    public String getNetwork() { return network; }
    public void setNetwork(String network) { this.network = network; }
    public String getPublishHost() { return publishHost; }
    public void setPublishHost(String publishHost) { this.publishHost = publishHost; }
    public String getNamespace() { return namespace; }
    public void setNamespace(String namespace) { this.namespace = namespace; }
    public String getKubeContext() { return kubeContext; }
    public void setKubeContext(String kubeContext) { this.kubeContext = kubeContext; }
    public String getCpu() { return cpu; }
    public void setCpu(String cpu) { this.cpu = cpu; }
    public String getMemory() { return memory; }
    public void setMemory(String memory) { this.memory = memory; }
    public Integer getReadyTimeoutSeconds() { return readyTimeoutSeconds; }
    public void setReadyTimeoutSeconds(Integer readyTimeoutSeconds) { this.readyTimeoutSeconds = readyTimeoutSeconds; }
    public Integer getMaxLifetimeSeconds() { return maxLifetimeSeconds; }
    public void setMaxLifetimeSeconds(Integer maxLifetimeSeconds) { this.maxLifetimeSeconds = maxLifetimeSeconds; }
    public String getTlsKeyStore() { return tlsKeyStore; }
    public void setTlsKeyStore(String tlsKeyStore) { this.tlsKeyStore = tlsKeyStore; }
    public String getTlsKeyStoreType() { return tlsKeyStoreType; }
    public void setTlsKeyStoreType(String tlsKeyStoreType) { this.tlsKeyStoreType = tlsKeyStoreType; }
    public String getTlsKeyStorePasswordEnv() { return tlsKeyStorePasswordEnv; }
    public void setTlsKeyStorePasswordEnv(String tlsKeyStorePasswordEnv) { this.tlsKeyStorePasswordEnv = tlsKeyStorePasswordEnv; }
    public String getDockerBinary() { return dockerBinary; }
    public void setDockerBinary(String dockerBinary) { this.dockerBinary = dockerBinary; }
    public String getKubectlBinary() { return kubectlBinary; }
    public void setKubectlBinary(String kubectlBinary) { this.kubectlBinary = kubectlBinary; }
}

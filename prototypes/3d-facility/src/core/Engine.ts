import * as THREE from 'three';
import { EffectComposer } from 'three/addons/postprocessing/EffectComposer.js';
import { OutputPass } from 'three/addons/postprocessing/OutputPass.js';
import { RenderPass } from 'three/addons/postprocessing/RenderPass.js';
import { UnrealBloomPass } from 'three/addons/postprocessing/UnrealBloomPass.js';
import { ShaderPass } from 'three/addons/postprocessing/ShaderPass.js';
import { RoomEnvironment } from 'three/addons/environments/RoomEnvironment.js';
import { VignetteShader } from 'three/addons/shaders/VignetteShader.js';

export type UpdateFn = (dt: number) => void;

/**
 * Owns renderer, scene, camera, post-processing and the frame loop.
 * Knows nothing about tests.
 *
 * Pipeline: RenderPass (HDR, 4× MSAA) → UnrealBloom (only bright emissives
 * exceed the threshold) → Vignette → OutputPass (Neutral tone mapping + sRGB).
 * A prefiltered RoomEnvironment gives metal and floor soft reflections.
 */
export class Engine {
  readonly renderer: THREE.WebGLRenderer;
  readonly scene = new THREE.Scene();
  readonly camera: THREE.PerspectiveCamera;
  private readonly composer: EffectComposer;
  private readonly bloom: UnrealBloomPass;
  private readonly updates: UpdateFn[] = [];
  private readonly timer = new THREE.Timer();

  constructor(container: HTMLElement) {
    this.renderer = new THREE.WebGLRenderer({ antialias: true, powerPreference: 'high-performance' });
    this.renderer.setPixelRatio(Math.min(window.devicePixelRatio, 2));
    this.renderer.setSize(window.innerWidth, window.innerHeight);
    this.renderer.outputColorSpace = THREE.SRGBColorSpace;
    // Neutral keeps status colours true (ACES shifts red / green and greys out)
    this.renderer.toneMapping = THREE.NeutralToneMapping;
    this.renderer.toneMappingExposure = 0.95;
    container.appendChild(this.renderer.domElement);

    this.camera = new THREE.PerspectiveCamera(72, window.innerWidth / window.innerHeight, 0.05, 200);
    this.camera.rotation.order = 'YXZ'; // yaw, then pitch – standard FPS order

    this.scene.background = new THREE.Color(0x05080d);
    this.scene.fog = new THREE.Fog(0x05080d, 22, 70);
    // Image-based lighting: cheap at runtime (one prefiltered cube map)
    const pmrem = new THREE.PMREMGenerator(this.renderer);
    this.scene.environment = pmrem.fromScene(new RoomEnvironment(), 0.04).texture;
    this.scene.environmentIntensity = 0.32;
    pmrem.dispose();

    // EffectComposer renders off-screen, where `antialias` has no effect:
    // multisample the target instead.
    const target = new THREE.WebGLRenderTarget(window.innerWidth, window.innerHeight, { type: THREE.HalfFloatType, samples: 4 });
    this.composer = new EffectComposer(this.renderer, target);
    this.composer.setPixelRatio(this.renderer.getPixelRatio());
    this.composer.setSize(window.innerWidth, window.innerHeight);
    this.composer.addPass(new RenderPass(this.scene, this.camera));
    this.bloom = new UnrealBloomPass(new THREE.Vector2(window.innerWidth, window.innerHeight), 0.5, 0.5, 0.85);
    this.composer.addPass(this.bloom);
    const vignette = new ShaderPass(VignetteShader);
    vignette.uniforms.offset.value = 0.95;
    vignette.uniforms.darkness.value = 1.05;
    this.composer.addPass(vignette);
    this.composer.addPass(new OutputPass());

    window.addEventListener('resize', () => this.onResize());
  }

  get canvas(): HTMLCanvasElement {
    return this.renderer.domElement;
  }

  onUpdate(fn: UpdateFn): void {
    this.updates.push(fn);
  }

  /**
   * Compiles the shaders of everything in the scene now (behind the loading
   * fade) instead of when a room first comes into view: otherwise the first
   * walk or fly-over into a new sector stutters. Capped, never blocks long.
   */
  precompile(maxMs = 4000): Promise<void> {
    const done = this.renderer.compileAsync(this.scene, this.camera).catch(() => undefined);
    return Promise.race([done, new Promise<void>((r) => setTimeout(r, maxMs))]).then(() => undefined);
  }

  start(): void {
    this.timer.connect(document);
    this.renderer.setAnimationLoop((t) => {
      this.timer.update(t);
      // Clamp dt so a background tab or a hitch never produces a huge step.
      const dt = Math.min(this.timer.getDelta(), 0.05);
      for (const fn of this.updates) fn(dt);
      this.composer.render(dt);
    });
  }

  private onResize(): void {
    this.camera.aspect = window.innerWidth / window.innerHeight;
    this.camera.updateProjectionMatrix();
    this.renderer.setSize(window.innerWidth, window.innerHeight);
    this.composer.setSize(window.innerWidth, window.innerHeight);
    this.bloom.resolution.set(window.innerWidth, window.innerHeight);
  }
}

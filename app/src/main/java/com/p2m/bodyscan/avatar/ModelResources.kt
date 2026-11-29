package com.p2m.bodyscan.avatar

import android.util.Log
import com.google.android.filament.Box
import com.google.android.filament.Engine
import com.google.android.filament.IndexBuffer
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.SurfaceOrientation
import com.google.android.filament.Texture
import com.google.android.filament.VertexBuffer
import io.github.sceneview.loaders.MaterialLoader
import io.github.sceneview.node.MeshNode
import io.github.sceneview.node.Node
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

private const val TAG = "AvatarGpu"

/**
 * Owns every Filament object created for one model (nodes, buffers, material instances, textures) and destroys
 * them in the correct order: renderables/entities first, then material instances, then textures, then buffers.
 * Must be created and used on the thread that owns the engine (main thread).
 */
class ModelResources(val engine: Engine, val materialLoader: MaterialLoader) {
    private val nodes = ArrayList<Node>()
    private val vertexBuffers = ArrayList<VertexBuffer>()
    private val indexBuffers = ArrayList<IndexBuffer>()
    private val materialInstances = ArrayList<MaterialInstance>()
    private val textures = ArrayList<Texture>()
    private var destroyed = false

    fun <T : Node> track(node: T): T { nodes.add(node); return node }

    fun plainNode(name: String): Node = track(Node(engine)).also { it.name = name }

    /** Lit PBR colour material (SceneView's opaque_colored). [argb] is an sRGB ARGB int. */
    fun colorInstance(argb: Int, roughness: Float, metallic: Float = 0f, reflectance: Float = 0.35f): MaterialInstance {
        val mi = materialLoader.createColorInstance(argb, metallic, roughness, reflectance)
        materialInstances.add(mi)
        return mi
    }

    fun track(mi: MaterialInstance): MaterialInstance { materialInstances.add(mi); return mi }

    fun track(t: Texture): Texture { textures.add(t); return t }

    /** Uploads [argb] (row 0 = top, straight alpha) as an sRGB RGBA8 2D texture with a mip chain. */
    fun argbTexture(argb: IntArray, width: Int, height: Int, mipmaps: Boolean = true): Texture {
        require(argb.size >= width * height) { "texture data too small" }
        val bytes = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until width * height) {
            val c = argb[i]
            bytes.put(((c ushr 16) and 0xFF).toByte())
            bytes.put(((c ushr 8) and 0xFF).toByte())
            bytes.put((c and 0xFF).toByte())
            bytes.put(((c ushr 24) and 0xFF).toByte())
        }
        bytes.rewind()
        var levels = 1
        if (mipmaps) { var s = max(width, height); while (s > 1) { s = s shr 1; levels++ } }
        val tex = Texture.Builder()
            .width(width).height(height).levels(levels)
            .sampler(Texture.Sampler.SAMPLER_2D)
            .format(Texture.InternalFormat.SRGB8_A8)
            .build(engine)
        textures.add(tex)
        tex.setImage(engine, 0, Texture.PixelBufferDescriptor(bytes, Texture.Format.RGBA, Texture.Type.UBYTE))
        if (levels > 1) tex.generateMipmaps(engine)
        return tex
    }

    /** Builds a renderable from [mesh] (positions, normals, optional uvs) and returns it tracked and shadow-free. */
    fun meshNode(mesh: MeshData, material: MaterialInstance, name: String): MeshNode {
        val n = mesh.vertexCount
        val posBuf = ByteBuffer.allocateDirect(n * 12).order(ByteOrder.nativeOrder()).asFloatBuffer()
        posBuf.put(mesh.positions); posBuf.rewind()
        val nrmBuf = ByteBuffer.allocateDirect(n * 12).order(ByteOrder.nativeOrder()).asFloatBuffer()
        nrmBuf.put(mesh.normals); nrmBuf.rewind()
        val uvBuf = ByteBuffer.allocateDirect(n * 8).order(ByteOrder.nativeOrder()).asFloatBuffer()
        mesh.uvs?.let { uvBuf.put(it) }
        uvBuf.rewind()

        // Tangent frames (quaternions) are what lit Filament materials read from the TANGENTS attribute.
        val quats = ByteBuffer.allocateDirect(n * 8).order(ByteOrder.nativeOrder()).asShortBuffer()
        val orientation = SurfaceOrientation.Builder().vertexCount(n).normals(nrmBuf).build()
        try { orientation.getQuatsAsShort(quats) } finally { orientation.destroy() }
        quats.rewind()

        val vb = VertexBuffer.Builder()
            .bufferCount(3)
            .vertexCount(n)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 12)
            .attribute(VertexBuffer.VertexAttribute.TANGENTS, 1, VertexBuffer.AttributeType.SHORT4, 0, 8)
            .normalized(VertexBuffer.VertexAttribute.TANGENTS)
            .attribute(VertexBuffer.VertexAttribute.UV0, 2, VertexBuffer.AttributeType.FLOAT2, 0, 8)
            .build(engine)
        vertexBuffers.add(vb)
        vb.setBufferAt(engine, 0, posBuf)
        vb.setBufferAt(engine, 1, quats)
        vb.setBufferAt(engine, 2, uvBuf)

        val ib: IndexBuffer
        if (n <= 65535) {
            ib = IndexBuffer.Builder().indexCount(mesh.indices.size).bufferType(IndexBuffer.Builder.IndexType.USHORT).build(engine)
            val sb = ByteBuffer.allocateDirect(mesh.indices.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
            for (i in mesh.indices) sb.put(i.toShort())
            sb.rewind()
            indexBuffers.add(ib)
            ib.setBuffer(engine, sb)
        } else {
            ib = IndexBuffer.Builder().indexCount(mesh.indices.size).bufferType(IndexBuffer.Builder.IndexType.UINT).build(engine)
            val ibuf = ByteBuffer.allocateDirect(mesh.indices.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
            ibuf.put(mesh.indices); ibuf.rewind()
            indexBuffers.add(ib)
            ib.setBuffer(engine, ibuf)
        }

        val b = mesh.bounds()
        val box = Box(
            (b[0] + b[3]) / 2f, (b[1] + b[4]) / 2f, (b[2] + b[5]) / 2f,
            (b[3] - b[0]) / 2f + 1e-4f, (b[4] - b[1]) / 2f + 1e-4f, (b[5] - b[2]) / 2f + 1e-4f,
        )
        val node = MeshNode(engine, RenderableManager.PrimitiveType.TRIANGLES, vb, ib, box, material)
        node.name = name
        node.isShadowCaster = false
        node.isShadowReceiver = false
        nodes.add(node)
        return node
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        for (n in nodes.asReversed()) guard("node ${n.name}") { n.destroy() }
        nodes.clear()
        for (m in materialInstances) guard("material instance") { materialLoader.destroyMaterialInstance(m) }
        materialInstances.clear()
        for (t in textures) guard("texture") { engine.destroyTexture(t) }
        textures.clear()
        for (b in indexBuffers) guard("index buffer") { engine.destroyIndexBuffer(b) }
        indexBuffers.clear()
        for (b in vertexBuffers) guard("vertex buffer") { engine.destroyVertexBuffer(b) }
        vertexBuffers.clear()
    }

    private inline fun guard(what: String, block: () -> Unit) {
        try { block() } catch (t: Throwable) { Log.w(TAG, "destroy $what failed", t) }
    }
}

// JNI 桥：把 Draco / meshopt 解码结果和 moon_fbx 的场景打包成简单的二进制块，由 Kotlin 解析
// （com.moonmodel.studio.core.nativebridge.MoonNative）。
#include <jni.h>

#include <cstdint>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

#include "draco/compression/decode.h"
#include "draco/mesh/mesh.h"
#include "meshoptimizer.h"

extern "C" {
#include "moon_fbx.h"
}

namespace {

struct Writer {
    std::vector<uint8_t> out;
    void bytes(const void *p, size_t n) {
        const uint8_t *b = static_cast<const uint8_t *>(p);
        out.insert(out.end(), b, b + n);
    }
    void i32(int32_t v) { bytes(&v, 4); }
    void u8(uint8_t v) { out.push_back(v); }
    void f32(float v) { bytes(&v, 4); }
    void f64(double v) { bytes(&v, 8); }
    void floats(const float *p, size_t n) {
        if (p) bytes(p, n * 4);
        else for (size_t i = 0; i < n; i++) f32(0);
    }
    void str(const char *s) {
        size_t n = s ? strlen(s) : 0;
        i32((int32_t)n);
        if (n) bytes(s, n);
    }
};

jbyteArray toJava(JNIEnv *env, const std::vector<uint8_t> &v) {
    jbyteArray arr = env->NewByteArray((jsize)v.size());
    if (arr && !v.empty()) env->SetByteArrayRegion(arr, 0, (jsize)v.size(), reinterpret_cast<const jbyte *>(v.data()));
    return arr;
}

void throwError(JNIEnv *env, const std::string &message) {
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls) env->ThrowNew(cls, message.c_str());
}

std::string jstr(JNIEnv *env, jstring s) {
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

void writeTexture(Writer &w, const mf_texture &t) {
    w.str(t.path);
    w.i32((int32_t)(t.data ? t.size : 0));
    if (t.data && t.size) w.bytes(t.data, t.size);
}

}  // namespace

extern "C" {

// 版本号：Kotlin 侧用来确认加载的是匹配的库。
JNIEXPORT jint JNICALL Java_com_moonmodel_studio_core_nativebridge_MoonNative_nativeVersion(JNIEnv *, jclass) {
    return 1;
}

// Draco 解码。输出：
//   i32 vertexCount, i32 indexCount, i32 attrCount, u32 indices[indexCount],
//   每个属性：i32 uniqueId, i32 components, i32 dracoDataType, f32 values[vertexCount * components]
JNIEXPORT jbyteArray JNICALL Java_com_moonmodel_studio_core_nativebridge_MoonNative_nativeDracoDecode(
    JNIEnv *env, jclass, jbyteArray data, jintArray uniqueIds) {
    jsize len = env->GetArrayLength(data);
    std::vector<char> buf((size_t)len);
    env->GetByteArrayRegion(data, 0, len, reinterpret_cast<jbyte *>(buf.data()));

    draco::DecoderBuffer db;
    db.Init(buf.data(), buf.size());
    draco::Decoder decoder;
    auto status = decoder.DecodeMeshFromBuffer(&db);
    if (!status.ok()) {
        throwError(env, std::string("Draco: ") + status.status().error_msg_string());
        return nullptr;
    }
    std::unique_ptr<draco::Mesh> mesh = std::move(status).value();
    const int32_t vcount = (int32_t)mesh->num_points();
    const int32_t fcount = (int32_t)mesh->num_faces();

    jsize idCount = env->GetArrayLength(uniqueIds);
    std::vector<jint> ids((size_t)idCount);
    env->GetIntArrayRegion(uniqueIds, 0, idCount, ids.data());

    Writer w;
    w.i32(vcount);
    w.i32(fcount * 3);
    w.i32((int32_t)ids.size());
    for (int32_t f = 0; f < fcount; f++) {
        const draco::Mesh::Face &face = mesh->face(draco::FaceIndex(f));
        for (int c = 0; c < 3; c++) w.i32((int32_t)face[c].value());
    }
    for (jint id : ids) {
        const draco::PointAttribute *att = mesh->GetAttributeByUniqueId((uint32_t)id);
        w.i32(id);
        if (!att) {
            w.i32(0);
            w.i32(0);
            continue;
        }
        const int comps = att->num_components();
        w.i32(comps);
        w.i32((int32_t)att->data_type());
        std::vector<float> value((size_t)comps);
        for (int32_t p = 0; p < vcount; p++) {
            draco::AttributeValueIndex avi = att->mapped_index(draco::PointIndex(p));
            if (!att->ConvertValue<float>(avi, (int8_t)comps, value.data())) std::fill(value.begin(), value.end(), 0.f);
            w.floats(value.data(), (size_t)comps);
        }
    }
    return toJava(env, w.out);
}

// meshopt（EXT_meshopt_compression）解码。mode: 0 ATTRIBUTES, 1 TRIANGLES, 2 INDICES；
// filter: 0 NONE, 1 OCTAHEDRAL, 2 QUATERNION, 3 EXPONENTIAL
JNIEXPORT jbyteArray JNICALL Java_com_moonmodel_studio_core_nativebridge_MoonNative_nativeMeshoptDecode(
    JNIEnv *env, jclass, jbyteArray data, jint count, jint stride, jint mode, jint filter) {
    jsize len = env->GetArrayLength(data);
    std::vector<unsigned char> src((size_t)len);
    env->GetByteArrayRegion(data, 0, len, reinterpret_cast<jbyte *>(src.data()));
    std::vector<unsigned char> dst((size_t)count * (size_t)stride);
    int rc = -1;
    switch (mode) {
        case 0: rc = meshopt_decodeVertexBuffer(dst.data(), (size_t)count, (size_t)stride, src.data(), src.size()); break;
        case 1: rc = meshopt_decodeIndexBuffer(dst.data(), (size_t)count, (size_t)stride, src.data(), src.size()); break;
        case 2: rc = meshopt_decodeIndexSequence(dst.data(), (size_t)count, (size_t)stride, src.data(), src.size()); break;
        default: break;
    }
    if (rc != 0) {
        throwError(env, "meshopt: decode failed (" + std::to_string(rc) + ")");
        return nullptr;
    }
    switch (filter) {
        case 1: meshopt_decodeFilterOct(dst.data(), (size_t)count, (size_t)stride); break;
        case 2: meshopt_decodeFilterQuat(dst.data(), (size_t)count, (size_t)stride); break;
        case 3: meshopt_decodeFilterExp(dst.data(), (size_t)count, (size_t)stride); break;
        default: break;
    }
    return toJava(env, dst);
}

// FBX：调用 moon_fbx（与 iOS 版同一份 C 代码），把 mf_scene 写成二进制块。格式见 FbxBlobReader.kt。
JNIEXPORT jbyteArray JNICALL Java_com_moonmodel_studio_core_nativebridge_MoonNative_nativeFbxLoad(JNIEnv *env, jclass, jstring path) {
    std::string p = jstr(env, path);
    char error[1024] = {0};
    mf_scene *s = mf_load(p.c_str(), error, sizeof(error));
    if (!s) {
        throwError(env, std::string(error[0] ? error : "unknown error"));
        return nullptr;
    }
    Writer w;
    w.bytes("MFB1", 4);
    w.i32((int32_t)s->node_count);
    for (size_t i = 0; i < s->node_count; i++) {
        const mf_node &n = s->nodes[i];
        w.str(n.name);
        w.i32(n.parent);
        w.floats(n.translation, 3);
        w.floats(n.rotation, 4);
        w.floats(n.scale, 3);
        w.u8(n.is_bone ? 1 : 0);
    }
    w.i32((int32_t)s->material_count);
    for (size_t i = 0; i < s->material_count; i++) {
        const mf_material &m = s->materials[i];
        w.str(m.name);
        w.floats(m.base_color, 4);
        w.f32(m.metallic);
        w.f32(m.roughness);
        w.floats(m.emission, 3);
        writeTexture(w, m.base_color_texture);
        writeTexture(w, m.normal_texture);
        writeTexture(w, m.roughness_texture);
        writeTexture(w, m.metallic_texture);
        writeTexture(w, m.emission_texture);
    }
    w.i32((int32_t)s->mesh_count);
    for (size_t i = 0; i < s->mesh_count; i++) {
        const mf_mesh &m = s->meshes[i];
        const size_t vc = m.vertex_count;
        w.str(m.name);
        w.i32(m.node);
        w.u8(m.skinned ? 1 : 0);
        w.i32((int32_t)vc);
        w.floats(m.positions, vc * 3);
        w.floats(m.normals, vc * 3);
        w.u8(m.uvs ? 1 : 0);
        if (m.uvs) w.floats(m.uvs, vc * 2);
        if (m.skinned) {
            for (size_t k = 0; k < vc * 4; k++) w.i32(m.joints[k]);
            w.floats(m.weights, vc * 4);
            w.i32((int32_t)m.bone_count);
            for (size_t b = 0; b < m.bone_count; b++) w.i32(m.bone_nodes[b]);
            w.floats(m.inverse_bind, m.bone_count * 16);
        }
        w.i32((int32_t)m.part_count);
        for (size_t pi = 0; pi < m.part_count; pi++) {
            const mf_part &part = m.parts[pi];
            w.i32(part.material);
            w.i32((int32_t)part.index_count);
            if (part.index_count) w.bytes(part.indices, part.index_count * 4);
        }
    }
    w.i32((int32_t)s->anim_count);
    for (size_t i = 0; i < s->anim_count; i++) {
        const mf_anim &a = s->anims[i];
        w.str(a.name);
        w.f64(a.duration);
        w.f64(a.fps);
        w.i32((int32_t)a.frame_count);
        w.i32((int32_t)a.track_count);
        for (size_t t = 0; t < a.track_count; t++) w.i32(a.track_nodes[t]);
        const size_t n = a.track_count * a.frame_count;
        w.floats(a.translations, n * 3);
        w.floats(a.rotations, n * 4);
        w.floats(a.scales, n * 3);
    }
    mf_free(s);
    return toJava(env, w.out);
}

}  // extern "C"
